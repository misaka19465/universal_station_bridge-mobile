#include "pack.h"
#include "message.h"
#include "text.h"

#include <string.h>

int pack77(const char* msg, uint8_t* c77)
{
    if (!msg || !c77)
        return -1;
    ftx_message_t message;
    if (ftx_message_encode(&message, NULL, msg) != FTX_MESSAGE_RC_OK)
        return -1;
    memcpy(c77, message.payload, FTX_PAYLOAD_LENGTH_BYTES);
    return 0;
}

int packtext77(const char* text, uint8_t* b77)
{
    if (!text || !b77)
        return -1;
    text = trim_front(text);
    size_t length = strlen(text);
    while (length > 0 && text[length - 1] == ' ')
        --length;
    if (length == 0 || length > 13)
        return -1;

    int digits[13] = { 0 };
    for (size_t j = 0; j < length; ++j)
    {
        digits[j] = nchar(to_upper(text[j]), FT8_CHAR_TABLE_FULL);
        if (digits[j] < 0)
            return -1;
    }

    // Clear the first 72 bits representing a long number
    for (int i = 0; i < 9; ++i)
    {
        b77[i] = 0;
    }

    // Now express the text as base-42 number stored
    // in the first 72 bits of b77
    for (int j = 0; j < 13; ++j)
    {
        // Multiply the long integer in b77 by 42
        uint16_t x = 0;
        for (int i = 8; i >= 0; --i)
        {
            x += b77[i] * (uint16_t)42;
            b77[i] = (x & 0xFF);
            x >>= 8;
        }

        x = (uint16_t)digits[j];
        // Here we double each added number in order to have the result multiplied
        // by two as well, so that it's a 71 bit number left-aligned in 72 bits (9 bytes)
        x <<= 1;

        // Now add the number to our long number
        for (int i = 8; i >= 0; --i)
        {
            if (x == 0)
                break;
            x += b77[i];
            b77[i] = (x & 0xFF);
            x >>= 8;
        }
    }

    // Set n3=0 (bits 71..73) and i3=0 (bits 74..76)
    b77[8] &= 0xFE;
    b77[9] = 0;
    return 0;
}
