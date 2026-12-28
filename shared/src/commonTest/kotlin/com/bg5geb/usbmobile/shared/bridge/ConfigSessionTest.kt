package com.bg5geb.usbmobile.shared.bridge

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ConfigSessionTest {
    private val Network.control get() = sockets.getValue(Endpoint.CONTROL)
    private fun Wire.writes(op: Op) = sent.filter { it.data.u8(0) == op.id }

    @Test
    fun localEditsSendOneCompleteConfigAndWaitForStorage() = runTest {
        device { session, network ->
            val control = network.control
            val base = session.refresh()
            val edited = base.settings.withAdc(Adc.HIGH).withPreset(Preset.DIGITAL)
                .withDb10(Preset.DIGITAL, false, -132).withMute(Preset.VOICE, true, true)
                .withWriter(Port.B, Writer.USB).withMode(KeyMode.BUG).withSpeed(51).withSwap(true)
                .withUsage(Contact.CW, 0x65).withLimit(Contact.PTT, 3600)
            assertFalse(session.currentState.showSaveActions)
            session.editConfig(edited)
            session.confirmModel(base, 2)
            session.submitConfig(base.settings)
            assertTrue(session.currentState.canApply)
            assertFalse(session.currentState.canChooseModel)
            assertTrue(control.writes(Op.APPLY).isEmpty())
            assertTrue(control.writes(Op.SELECT).isEmpty())

            control.storage = 0x10c
            session.submitConfig(edited)
            session.submitConfig(edited)
            session.editConfig(edited.withSpeed(12))
            session.discardConfig(edited)
            advanceTimeBy(1100)
            val saving = session.currentState
            assertTrue(saving.saving)
            assertFalse(saving.canApply)
            assertEquals(edited.config, saving.snapshot?.config)
            assertEquals(edited, saving.draft)
            assertContentEquals(byteArrayOf(4) + epochBytes(7) + edited.config.encode(), control.writes(Op.APPLY).single().data)

            control.storage = 0
            val saved = session.state.first { !it.saving }
            assertNull(saved.draft)
            assertNull(saved.saveNotice)
            assertFalse(saved.showSaveActions)
            assertEquals(edited.config, session.refresh().config)
            assertEquals(Endpoint.entries.toSet(), network.sockets.keys)
            assertTrue(control.sent.none { it.data.u8(0) in 5..6 })
        }
    }

    @Test
    fun persistenceFailureRestoresActionsOnceAndRetryUsesEffectiveValues() = runTest {
        device { session, network ->
            val control = network.control
            val edited = session.refresh().settings.withSpeed(32)
            session.editConfig(edited)
            control.storage = 0x10c
            session.submitConfig(edited)
            runCurrent()
            control.storage = 0x1102
            val failed = session.state.first { !it.saving }
            val notice = assertNotNull(failed.saveNotice)
            assertTrue(notice.storageFailed)
            assertEquals(edited.config, failed.snapshot?.config)
            assertTrue(failed.canApply)
            session.dismissNotice(notice)
            advanceTimeBy(2000)
            assertNull(session.currentState.saveNotice)
            assertEquals(1, control.writes(Op.APPLY).size)
            session.submitConfig(assertNotNull(failed.draft))
            runCurrent()
            assertNotNull(session.currentState.saveNotice)
            assertNotNull(session.currentState.draft)
            assertContentEquals(byteArrayOf(4) + epochBytes(8) + edited.config.encode(), control.writes(Op.APPLY).last().data)
            session.discardConfig(assertNotNull(session.currentState.draft))
            assertTrue(session.currentState.canRetrySave)
            assertEquals(edited.config, session.refresh().config)
            assertEquals(2, control.writes(Op.APPLY).size)
            control.storage = 0
            session.submitConfig(assertNotNull(session.currentState.snapshot).settings)
            runCurrent()
            assertEquals(3, control.writes(Op.APPLY).size)
            assertFalse(session.currentState.showSaveActions)
        }
    }

    @Test
    fun invalidAndRejectedChangesRemainEditableAndDoNotRepeat() = runTest {
        device { session, network ->
            val original = session.refresh().settings
            val invalid = original.withUsage(Contact.CW, original.config.ptt.usage)
            session.editConfig(invalid)
            session.submitConfig(invalid)
            runCurrent()
            assertTrue(network.control.writes(Op.APPLY).isEmpty())
            assertEquals(ConfigProblem.DUPLICATE_KEY, session.currentState.saveNotice?.problem)
            session.editConfig(original)
            assertNull(session.currentState.draft)
            val valid = original.withSpeed(5)
            session.editConfig(valid)
            network.control.applyResult = ResultCode.DENIED
            session.submitConfig(valid)
            advanceTimeBy(1600)
            assertEquals(ChangeState.REJECTED, session.currentState.saveNotice?.change)
            assertEquals(1, network.control.writes(Op.APPLY).size)
            assertTrue(session.currentState.canApply)
            session.discardConfig(valid)
            assertFalse(session.currentState.showSaveActions)
        }
    }

    @Test
    fun pollingMergesChangesAndLocalEditsWinOnTheSameField() = runTest {
        device { session, network ->
            val control = network.control
            val base = session.refresh()
            val edited = base.settings.withSpeed(16).withDb10(Preset.VOICE, true, -17)
            session.editConfig(edited)
            val remote = base.settings.withSpeed(35).withAdc(Adc.HIGH).withMute(Preset.VOICE, false, true)
            control.config = remote.config.encode()
            control.epoch++
            advanceTimeBy(900)
            val expected = remote.withSpeed(16).withDb10(Preset.VOICE, true, -17).config
            assertEquals(expected, session.currentState.draft?.config)
            assertTrue(session.currentState.canApply)
            assertNull(session.currentState.saveNotice)
            assertTrue(control.writes(Op.APPLY).isEmpty())
            session.submitConfig(edited)
            runCurrent()
            assertFalse(session.currentState.showSaveActions)
            assertNull(session.currentState.saveNotice)
            assertContentEquals(byteArrayOf(4) + epochBytes(8) + expected.encode(), control.writes(Op.APPLY).single().data)
        }
    }

    @Test
    fun staleApplyMergesAndRetriesWithinOneSave() = runTest {
        device { session, network ->
            val control = network.control
            val base = session.refresh()
            val edited = base.settings.withSpeed(16).withDb10(Preset.VOICE, true, -17)
            session.editConfig(edited)
            val remote = base.settings.withSpeed(35).withAdc(Adc.HIGH).withMute(Preset.VOICE, false, true)
            control.config = remote.config.encode()
            control.epoch++
            session.submitConfig(edited)
            runCurrent()
            val expected = remote.withSpeed(16).withDb10(Preset.VOICE, true, -17).config
            assertEquals(2, control.writes(Op.APPLY).size)
            assertContentEquals(byteArrayOf(4) + epochBytes(8) + expected.encode(), control.writes(Op.APPLY).last().data)
            assertEquals(expected, session.currentState.snapshot?.config)
            assertFalse(session.currentState.showSaveActions)
            assertNull(session.currentState.saveNotice)
        }
    }

    @Test
    fun matchingReadbackClearsActionsWithoutAnotherWrite() = runTest {
        device { session, network ->
            val edited = session.refresh().settings.withSpeed(15)
            session.editConfig(edited)
            network.control.config = edited.config.encode()
            network.control.epoch++
            advanceTimeBy(800)
            assertNull(session.currentState.draft)
            assertFalse(session.currentState.showSaveActions)
            assertNull(session.currentState.saveNotice)
            assertTrue(network.control.writes(Op.APPLY).isEmpty())
        }
    }

    @Test
    fun repeatedStaleResponsesStopAndLeaveChangesEditable() = runTest {
        device { session, network ->
            val edited = session.refresh().settings.withSpeed(15)
            session.editConfig(edited)
            network.control.applyResult = ResultCode.STALE
            session.submitConfig(edited)
            advanceTimeBy(3200)
            assertEquals(3, network.control.writes(Op.APPLY).size)
            assertTrue(session.currentState.canApply)
            assertEquals(edited.config, session.currentState.draft?.config)
            assertNotNull(session.currentState.saveNotice)
        }
    }

    @Test
    fun timeoutAndDisconnectNeverReplayAnApplyEvenAtTheSameEpoch() = runTest {
        device { session, network ->
            val control = network.control
            val edited = session.refresh().settings.withSwap(true)
            session.editConfig(edited)
            control.noReply = true
            session.submitConfig(edited)
            session.state.first { it.control.connection == Connection.RETRYING }
            val restored = session.state.first { it.connection == Connection.CONNECTED }
            assertEquals(ChangeState.UNCONFIRMED, restored.configChange)
            assertEquals(ChangeState.UNCONFIRMED, restored.saveNotice?.change)
            assertNull(restored.draft)
            assertEquals(1, control.writes(Op.APPLY).size)
            session.submitConfig(edited)
            runCurrent()
            assertTrue(network.control.writes(Op.APPLY).isEmpty())
            session.disconnect()
            session.state.first { it.connection == Connection.CLOSED }
            session.connect()
            session.state.first { it.connection == Connection.CONNECTED }
            assertNull(session.currentState.draft)
            session.submitConfig(edited)
            runCurrent()
            assertTrue(network.control.writes(Op.APPLY).isEmpty())
            assertTrue(session.currentState.canEdit)
        }
    }

    @Test
    fun unsavedEditsNeverCrossWriteToAnotherDeviceAfterReconnect() = runTest {
        device { session, network ->
            // 1. 显式断开后连到同子板、同机型的第二台 USB
            val first = session.refresh()
            session.editConfig(first.settings.withDb10(Preset.VOICE, true, 125))
            assertNotNull(session.currentState.draft)
            session.disconnect()
            session.state.first { it.connection == Connection.CLOSED }
            assertNull(session.currentState.draft)
            session.connect()
            session.state.first { it.connection == Connection.CONNECTED }
            assertNull(session.currentState.draft)
            val second = assertNotNull(session.currentState.snapshot)
            assertEquals(first.config.voice.txDb10, second.config.voice.txDb10)
            val onlySpeed = second.settings.withSpeed(28)
            session.editConfig(onlySpeed)
            session.submitConfig(onlySpeed)
            runCurrent()
            assertEquals(first.config.voice.txDb10, decodeConfig(network.control.config).voice.txDb10)
            assertEquals(28, decodeConfig(network.control.config).wpm)

            // 2. 切到后台切换热点再返回前台
            session.editConfig(assertNotNull(session.currentState.snapshot).settings.withDb10(Preset.VOICE, true, 150))
            assertNotNull(session.currentState.draft)
            session.setForeground(false)
            session.state.first { it.connection == Connection.CLOSED }
            assertNull(session.currentState.draft)
            session.setForeground(true)
            session.state.first { it.connection == Connection.CONNECTED }
            assertNull(session.currentState.draft)

            // 3. 控制口闪断重连（可能已切到另一台同预设 USB）
            val beforeDrop = assertNotNull(session.currentState.snapshot)
            session.editConfig(beforeDrop.settings.withDb10(Preset.VOICE, true, 180))
            assertNotNull(session.currentState.draft)
            network.control.close()
            session.state.first { it.control.connection == Connection.RETRYING }
            session.state.first { it.connection == Connection.CONNECTED }
            assertNull(session.currentState.draft)
            val afterDrop = assertNotNull(session.currentState.snapshot).settings.withSwap(true)
            session.editConfig(afterDrop)
            session.submitConfig(afterDrop)
            runCurrent()
            assertEquals(first.config.voice.txDb10, decodeConfig(network.control.config).voice.txDb10)
            assertTrue(decodeConfig(network.control.config).swap)
        }
    }

    @Test
    fun inhibitIsIndependentOfEditsAndOnlyUnlocksTheCurrentDeviceState() = runTest {
        device { session, network ->
            val control = network.control
            val edited = session.refresh().settings.withMode(KeyMode.ULTIMATIC)
            session.editConfig(edited)
            session.inhibitTx()
            runCurrent()
            val locked = assertNotNull(session.currentState.snapshot)
            assertTrue(locked.status.txDisabled)
            assertTrue(session.currentState.canApply)
            assertEquals(edited.config, session.currentState.draft?.config)
            assertTrue(session.currentState.canEnableTx)
            assertEquals(listOf(1), control.writes(Op.DISABLE).map { it.data.u8(1) })
            control.epoch++
            session.confirmTxAllowed(locked)
            runCurrent()
            assertEquals(ChangeState.STALE, session.currentState.txChange)
            assertTrue(session.currentState.canEnableTx)
            session.confirmTxAllowed(assertNotNull(session.currentState.snapshot))
            runCurrent()
            assertFalse(assertNotNull(session.currentState.snapshot).status.txDisabled)
            assertEquals(listOf(1, 0), control.writes(Op.DISABLE).map { it.data.u8(1) })
            assertTrue(control.writes(Op.KEYS).isEmpty())
            assertTrue(control.writes(Op.APPLY).isEmpty())
        }
    }

    @Test
    fun okReplyWithDifferentEffectiveValuesCannotClearEdits() = runTest {
        device { session, network ->
            val edited = session.refresh().settings.withLimit(Contact.PTT, 30)
            session.editConfig(edited)
            network.control.acceptConfig = false
            session.submitConfig(edited)
            runCurrent()
            assertEquals(edited.config, session.currentState.draft?.config)
            assertTrue(session.currentState.canApply)
            assertEquals(ChangeState.STALE, session.currentState.saveNotice?.change)
            assertEquals(1, network.control.writes(Op.APPLY).size)
        }
    }

    @Test
    fun lostEnableReplyIsNeverResentOrFollowedByAKeyPress() = runTest {
        device { session, network ->
            val control = network.control
            session.inhibitTx()
            runCurrent()
            val locked = assertNotNull(session.currentState.snapshot)
            control.dropReply = Op.DISABLE
            session.confirmTxAllowed(locked)
            session.state.first { it.control.connection == Connection.RETRYING }
            val restored = session.state.first { it.control.connection == Connection.CONNECTED }
            assertEquals(ChangeState.UNCONFIRMED, restored.txChange)
            assertFalse(assertNotNull(restored.snapshot).status.txDisabled)
            assertEquals(listOf(1, 0), control.writes(Op.DISABLE).map { it.data.u8(1) })
            advanceTimeBy(2000)
            assertTrue(network.control.sent.none { it.data.u8(0) in 4..6 })
        }
    }
}
