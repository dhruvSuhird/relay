package dev.relay.common.crypto;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Encrypts secrets that must be read back later, using AES-256-GCM.
 *
 * <p>Output layout: version (1 byte), IV (12 bytes), then ciphertext with its 16-byte tag. The
 * owner's ID is authenticated but not stored, so a value copied to another row fails to decrypt.
 */
public class SecretCipher {

  private static final String ALGORITHM = "AES/GCM/NoPadding";
  private static final byte VERSION = 1;
  private static final int IV_BYTES = 12;
  private static final int TAG_BYTES = 16;
  private static final int HEADER_BYTES = 1 + IV_BYTES;

  private final SecureRandom random = new SecureRandom();
  private final SecretKeySpec key;

  public SecretCipher(byte[] key) {
    this.key = new SecretKeySpec(key, "AES");
  }

  public byte[] encrypt(String plaintext, UUID ownerId) {
    // Reusing an IV with the same key breaks GCM, so every call gets a fresh one.
    byte[] iv = new byte[IV_BYTES];
    random.nextBytes(iv);
    try {
      byte[] ciphertext =
          cipher(Cipher.ENCRYPT_MODE, iv, ownerId)
              .doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
      return ByteBuffer.allocate(HEADER_BYTES + ciphertext.length)
          .put(VERSION)
          .put(iv)
          .put(ciphertext)
          .array();
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("AES-GCM encryption failed", e);
    }
  }

  public String decrypt(byte[] encrypted, UUID ownerId) {
    if (encrypted.length < HEADER_BYTES + TAG_BYTES) {
      throw new SecretDecryptionException("Encrypted value is too short");
    }
    ByteBuffer buffer = ByteBuffer.wrap(encrypted);
    byte version = buffer.get();
    if (version != VERSION) {
      throw new SecretDecryptionException("Unknown encryption format version " + version);
    }
    byte[] iv = new byte[IV_BYTES];
    buffer.get(iv);
    byte[] ciphertext = new byte[buffer.remaining()];
    buffer.get(ciphertext);
    try {
      return new String(
          cipher(Cipher.DECRYPT_MODE, iv, ownerId).doFinal(ciphertext), StandardCharsets.UTF_8);
    } catch (GeneralSecurityException e) {
      throw new SecretDecryptionException("Encrypted value could not be authenticated", e);
    }
  }

  private Cipher cipher(int mode, byte[] iv, UUID ownerId) throws GeneralSecurityException {
    Cipher cipher = Cipher.getInstance(ALGORITHM);
    cipher.init(mode, key, new GCMParameterSpec(TAG_BYTES * 8, iv));
    cipher.updateAAD(
        ByteBuffer.allocate(16)
            .putLong(ownerId.getMostSignificantBits())
            .putLong(ownerId.getLeastSignificantBits())
            .array());
    return cipher;
  }
}
