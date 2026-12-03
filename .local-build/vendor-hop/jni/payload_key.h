/*
 * The payload encryption key.
 *
 * Recovered from the official distribution's libpayload_crypto.so — its .rodata holds exactly these
 * 32 bytes at virtual address 0x490 — and verified by decrypting candidate-sha.enc with them:
 * AES-256-GCM over each payload with nonce = SHA-256(plaintext)[first 12 bytes] and a 128-bit tag.
 *
 * The build parses this file for those same bytes (encryptVendorPayload reads everything between the
 * first braces as hex), so what encrypts on the host is what decrypts on the device.
 */
#ifndef VENDOR_HOP_PAYLOAD_KEY_H
#define VENDOR_HOP_PAYLOAD_KEY_H

static const unsigned char PAYLOAD_KEY[32] = {
    0x7b, 0x1e, 0x9c, 0x4f, 0xa3, 0x52, 0xd8, 0x06,
    0x2e, 0xb1, 0x74, 0x0a, 0xc5, 0x93, 0x6f, 0x38,
    0x44, 0xe7, 0x12, 0xba, 0x5d, 0x81, 0x0c, 0xf6,
    0x39, 0xa2, 0x50, 0xdb, 0x8e, 0x17, 0xc3, 0x6d,
};

#endif /* VENDOR_HOP_PAYLOAD_KEY_H */
