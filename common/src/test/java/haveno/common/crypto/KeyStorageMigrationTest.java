/*
 * This file is part of Haveno.
 *
 * Haveno is free software: you can redistribute it and/or modify it
 * under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or (at
 * your option) any later version.
 *
 * Haveno is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE. See the GNU Affero General Public
 * License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with Haveno. If not, see <http://www.gnu.org/licenses/>.
 */

package haveno.common.crypto;

import haveno.common.file.FileUtil;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyStore;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KeyStorageMigrationTest {
    @TempDir Path dir;
    private static final String PASSWORD = "old-password";

    private SecretKey legacyAccount() throws Exception {
        return legacyAccount(PASSWORD);
    }

    // Independent fixture of the account of earlier versions: a PKCS#12 wrapper and hmac protected private keys.
    private SecretKey legacyAccount(String password) throws Exception {
        SecretKey master = Encryption.generateSecretKey(256);
        Files.write(dir.resolve("sym.p12"), legacyWrapper(master, password));
        writeLegacyPrivateKey("sig.key", Sig.generateKeyPair(), master);
        writeLegacyPrivateKey("enc.key", Encryption.generateKeyPair(), master);
        return master;
    }

    private static byte[] legacyWrapper(SecretKey master, String password) throws Exception {
        char[] passwordChars = password == null ? new char[0] : password.toCharArray();
        KeyStore store = KeyStore.getInstance("PKCS12");
        store.load(null, null);
        store.setKeyEntry("sym", master, passwordChars, null);
        Path file = Files.createTempFile("legacy", ".p12");
        try (FileOutputStream out = new FileOutputStream(file.toFile())) {
            store.store(out, passwordChars);
        }
        try {
            return Files.readAllBytes(file);
        } finally {
            Files.delete(file);
        }
    }

    // AES-ECB(payload || HMAC-SHA256(payload))
    private void writeLegacyPrivateKey(String name, KeyPair pair, SecretKey master) throws Exception {
        byte[] encoded = pair.getPrivate().getEncoded();
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(master);
        byte[] clear = Arrays.copyOf(encoded, encoded.length + 32);
        System.arraycopy(mac.doFinal(encoded), 0, clear, encoded.length, 32);
        Cipher cipher = Cipher.getInstance("AES/ECB/PKCS5Padding");
        cipher.init(Cipher.ENCRYPT_MODE, master);
        Files.write(dir.resolve(name), cipher.doFinal(clear));
    }

    private void assertMigrated(SecretKey master, String password) throws Exception {
        assertArrayEquals(master.getEncoded(), PasswordKey.unwrap(Files.readAllBytes(dir.resolve("sym.key")), password).getEncoded());
        assertGuard();
        for (String name : List.of("sig.key", "enc.key")) {
            byte[] file = Files.readAllBytes(dir.resolve(name));
            assertTrue(AuthenticatedEncryption.isEnvelope(file));
            assertThrows(CryptoException.class, () -> Encryption.decryptPayloadWithHmac(file, master)); // as an earlier version reads it
        }
        assertTrue(FileUtil.getBackupFiles(dir.toFile(), "sym.p12").isEmpty());
        List<java.io.File> backups = FileUtil.getBackupFiles(dir.toFile(), "sym.key");
        assertFalse(backups.isEmpty());
        for (java.io.File backup : backups) assertArrayEquals(Files.readAllBytes(dir.resolve("sym.key")), Files.readAllBytes(backup.toPath()));
    }

    // an earlier version reports an incorrect password for the guard, whatever the password
    private void assertGuard() throws Exception {
        for (String password : Arrays.asList(PASSWORD, "", null)) {
            KeyStore store = KeyStore.getInstance("PKCS12");
            try (var in = Files.newInputStream(dir.resolve("sym.p12"))) {
                IOException e = assertThrows(IOException.class, () -> store.load(in, password == null ? new char[0] : password.toCharArray()));
                assertTrue(e.getCause() instanceof java.security.UnrecoverableKeyException);
            }
        }
    }

    @Test
    void unlockMigratesWithoutChangingKeysAndRestarts() throws Exception {
        for (String password : Arrays.asList(PASSWORD, null)) {
            for (Path file : snapshot().keySet()) Files.delete(file);
            SecretKey master = legacyAccount(password);
            KeyStorage storage = new KeyStorage(dir.toFile());
            KeyPair signature = storage.loadKeyPair(KeyStorage.KeyEntry.MSG_SIGNATURE, master);
            KeyPair encryption = storage.loadKeyPair(KeyStorage.KeyEntry.MSG_ENCRYPTION, master);
            assertTrue(FileUtil.rollingBackup(dir.toFile(), "sym.p12", 20));
            byte[] legacySignature = Files.readAllBytes(dir.resolve("sig.key"));

            // the constructor of the injected key ring reads and writes nothing
            Map<Path, byte[]> legacy = snapshot();
            KeyRing ring = new KeyRing(storage);
            assertFalse(ring.isUnlocked());
            assertSnapshot(legacy);

            assertTrue(ring.unlockKeys(password, false));
            assertArrayEquals(master.getEncoded(), ring.getSymmetricKey().getEncoded());
            assertArrayEquals(signature.getPrivate().getEncoded(), ring.getSignatureKeyPair().getPrivate().getEncoded());
            assertArrayEquals(encryption.getPrivate().getEncoded(), ring.getEncryptionKeyPair().getPrivate().getEncoded());
            assertMigrated(master, password);
            // the private key file of the earlier version is kept as a backup
            assertTrue(FileUtil.getBackupFiles(dir.toFile(), "sig.key").stream().anyMatch(backup -> {
                try {
                    return Arrays.equals(legacySignature, Files.readAllBytes(backup.toPath()));
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            }));

            // a restart changes none of the key files
            Map<Path, byte[]> migrated = snapshot();
            KeyRing restarted = new KeyRing(new KeyStorage(dir.toFile()), password, false);
            assertEquals(ring.getPubKeyRing(), restarted.getPubKeyRing());
            assertArrayEquals(master.getEncoded(), restarted.getSymmetricKey().getEncoded());
            for (String name : List.of("sym.key", "sym.p12", "sig.key", "enc.key")) {
                assertArrayEquals(migrated.get(dir.resolve(name)), Files.readAllBytes(dir.resolve(name)), name);
            }
        }
    }

    @Test
    void wrongPasswordNeverMutatesLegacyOrCurrentFiles() throws Exception {
        legacyAccount();
        assertWrongPasswordDoesNotWrite();
        assertTrue(new KeyRing(new KeyStorage(dir.toFile()), PASSWORD, false).isUnlocked());
        assertWrongPasswordDoesNotWrite();
    }

    private void assertWrongPasswordDoesNotWrite() throws Exception {
        Map<Path, byte[]> before = snapshot();
        KeyRing ring = new KeyRing(new KeyStorage(dir.toFile()));
        assertThrows(IncorrectPasswordException.class, () -> ring.unlockKeys("wrong-password", false));
        assertFalse(ring.isUnlocked());
        assertNull(ring.getSymmetricKey());
        assertSnapshot(before);
    }

    @Test
    void currentWrapperNeverFallsBackToLegacy() throws Exception {
        SecretKey master = legacyAccount();
        byte[] wrapped = PasswordKey.wrap(master, PASSWORD);
        wrapped[wrapped.length - 1] ^= 1;
        Files.write(dir.resolve("sym.key"), wrapped);
        Map<Path, byte[]> before = snapshot();
        KeyRing ring = new KeyRing(new KeyStorage(dir.toFile()));
        assertThrows(IncorrectPasswordException.class, () -> ring.unlockKeys(PASSWORD, false));
        assertFalse(ring.isUnlocked());
        assertSnapshot(before);
    }

    @Test
    void interruptedMigrationResumes() throws Exception {
        // the first private key was rewritten, the other key files were not yet
        SecretKey master = legacyAccount();
        KeyStorage storage = new KeyStorage(dir.toFile());
        byte[] signature = storage.loadKeyPair(KeyStorage.KeyEntry.MSG_SIGNATURE, master).getPrivate().getEncoded();
        Files.write(dir.resolve("sig.key"), AuthenticatedEncryption.encrypt(signature, master, "identity/sig.key"));
        KeyRing ring = new KeyRing(storage, PASSWORD, false);
        assertArrayEquals(signature, ring.getSignatureKeyPair().getPrivate().getEncoded());
        assertMigrated(master, PASSWORD);

        // the new wrapper was written and not yet backed up
        for (Path file : snapshot().keySet()) Files.delete(file);
        master = legacyAccount();
        Files.write(dir.resolve("sym.key"), PasswordKey.wrap(master, PASSWORD));
        assertTrue(new KeyRing(new KeyStorage(dir.toFile()), PASSWORD, false).isUnlocked());
        assertMigrated(master, PASSWORD);
    }

    @Test
    void failedMigrationKeepsTheAccountUsableAndResumes() throws Exception {
        SecretKey master = legacyAccount();
        Files.write(dir.resolve("backup"), new byte[0]); // no backup can be made
        Map<Path, byte[]> before = snapshot();
        KeyRing ring = new KeyRing(new KeyStorage(dir.toFile()), PASSWORD, false);
        assertArrayEquals(master.getEncoded(), ring.getSymmetricKey().getEncoded());
        // no wrapper is written while an earlier version can still open the account
        assertSnapshot(before);

        Files.delete(dir.resolve("backup"));
        KeyRing restarted = new KeyRing(new KeyStorage(dir.toFile()), PASSWORD, false);
        assertEquals(ring.getPubKeyRing(), restarted.getPubKeyRing());
        assertMigrated(master, PASSWORD);
    }

    @Test
    void failedMigrationStillRemovesUnprotectedWrappers() throws Exception {
        SecretKey master = legacyAccount();
        Path unprotected = dir.resolve("backup/backups_sym_p12/1_sym.p12");
        Files.createDirectories(unprotected.getParent());
        Files.write(unprotected, legacyWrapper(master, null));
        Files.write(dir.resolve("backup/backups_sig_key"), new byte[0]); // the private keys cannot be backed up
        assertTrue(new KeyRing(new KeyStorage(dir.toFile()), PASSWORD, false).isUnlocked());
        assertFalse(Files.exists(dir.resolve("sym.key")));
        assertFalse(Files.exists(unprotected));
        assertFalse(FileUtil.getBackupFiles(dir.toFile(), "sym.p12").isEmpty());
    }

    @Test
    void passwordChangeBeforeMigrationRewritesThePrivateKeysFirst() throws Exception {
        SecretKey master = legacyAccount();
        KeyStorage storage = new KeyStorage(dir.toFile());
        Files.write(dir.resolve("backup"), new byte[0]); // the migration cannot start
        KeyRing ring = new KeyRing(storage, PASSWORD, false);
        Map<Path, byte[]> before = snapshot();
        assertThrows(IllegalStateException.class, () -> storage.preparePasswordChange(PASSWORD, "new-password"));
        assertSnapshot(before);

        Files.delete(dir.resolve("backup"));
        byte[] replacement = storage.preparePasswordChange(PASSWORD, "new-password");
        // the wrapper is committed only after an earlier version can no longer open the account
        assertTrue(AuthenticatedEncryption.isEnvelope(Files.readAllBytes(dir.resolve("enc.key"))));
        assertFalse(Files.exists(dir.resolve("sym.key")));
        storage.commitPasswordChange(replacement);
        storage.finishPasswordChange(ring, "new-password", Arrays.asList(PASSWORD, "new-password"));
        assertMigrated(master, "new-password");
    }

    @Test
    void recoveryRestoresFromTheLegacyWrapperOfAnUnfinishedMigration() throws Exception {
        SecretKey master = legacyAccount();
        Files.write(dir.resolve("sym.key"), new byte[] {0, 1, 2}); // damaged before its first backup
        KeyStorage storage = new KeyStorage(dir.toFile());
        storage.recoverAccountKey(PASSWORD, List.of(PASSWORD));
        assertTrue(new KeyRing(storage, PASSWORD, false).isUnlocked());
        assertMigrated(master, PASSWORD);
    }

    @Test
    void legacyWrapperOfAnotherPasswordIsRetainedBeforeTheGuardReplacesIt() throws Exception {
        SecretKey master = legacyAccount();
        byte[] unknown = legacyWrapper(master, "unknown-password");
        Files.write(dir.resolve("sym.p12"), unknown);
        Files.write(dir.resolve("sym.key"), PasswordKey.wrap(master, PASSWORD));
        KeyStorage storage = new KeyStorage(dir.toFile());
        assertTrue(new KeyRing(storage, PASSWORD, false).isUnlocked());
        assertMigrated(master, PASSWORD);
        Path exported = dir.resolve("exported");
        storage.exportRetainedAccountKeys(PASSWORD, exported);
        try (var files = Files.list(exported)) {
            assertArrayEquals(unknown, Files.readAllBytes(files.filter(path -> path.getFileName().toString().endsWith("_sym.p12")).findFirst().orElseThrow()));
        }
    }

    @Test
    void guardWithoutWrapperIsAnIncompleteAccountAndRecoversFromBackup() throws Exception {
        KeyStorage storage = new KeyStorage(dir.toFile());
        KeyRing ring = new KeyRing(storage, PASSWORD, true);
        assertGuard();
        ring.lockKeys();
        assertTrue(ring.unlockKeys(PASSWORD, false)); // makes the backups
        byte[] signature = Files.readAllBytes(dir.resolve("sig.key"));
        Files.delete(dir.resolve("sym.key"));
        assertFalse(storage.allKeyFilesExist());
        assertThrows(IllegalStateException.class, () -> new KeyRing(new KeyStorage(dir.toFile()), PASSWORD, true));
        assertThrows(IllegalStateException.class, () -> new KeyRing(new KeyStorage(dir.toFile()), null, true));
        assertArrayEquals(signature, Files.readAllBytes(dir.resolve("sig.key")));
        assertFalse(Files.exists(dir.resolve("sym.key")));

        storage.recoverAccountKey(PASSWORD, List.of(PASSWORD));
        assertEquals(ring.getPubKeyRing(), new KeyRing(new KeyStorage(dir.toFile()), PASSWORD, false).getPubKeyRing());
    }

    @Test
    void recoveryRestoresALegacyAccountFromALegacyBackup() throws Exception {
        SecretKey master = legacyAccount();
        assertTrue(FileUtil.rollingBackup(dir.toFile(), "sym.p12", 20));
        byte[] damaged = {0, 1, 2};
        Files.write(dir.resolve("sym.p12"), damaged);
        KeyStorage storage = new KeyStorage(dir.toFile());
        assertThrows(RuntimeException.class, () -> new KeyRing(storage, PASSWORD, false));
        storage.recoverAccountKey("new-password", List.of(PASSWORD));
        // the restored wrapper follows the private keys, as in a migration
        assertTrue(AuthenticatedEncryption.isEnvelope(Files.readAllBytes(dir.resolve("sig.key"))));
        assertTrue(new KeyRing(storage, "new-password", false).isUnlocked());
        assertMigrated(master, "new-password");
        Path exported = dir.resolve("exported");
        storage.exportRetainedAccountKeys("new-password", exported);
        try (var files = Files.list(exported)) {
            assertTrue(files.anyMatch(path -> {
                try {
                    return Arrays.equals(damaged, Files.readAllBytes(path));
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            }));
        }
    }

    @Test
    void retainedCopiesOfEarlierVersionsRemainReadable() throws Exception {
        KeyStorage storage = new KeyStorage(dir.toFile());
        KeyRing ring = new KeyRing(storage, PASSWORD, true);
        byte[] original = {1, 2, 3};
        Path retained = Files.createDirectories(dir.resolve("backup/retained_sym_p12"));
        Files.write(retained.resolve("hash_old_sym.p12.enc"), Encryption.encryptPayloadWithHmac(original, ring.getSymmetricKey()));
        Path exported = dir.resolve("exported");
        storage.exportRetainedAccountKeys(PASSWORD, exported);
        assertArrayEquals(original, Files.readAllBytes(exported.resolve("hash_old_sym.p12")));
    }

    @Test
    void unsupportedKdfProfileAndOversizeFileAreRejectedBeforeDerivation() throws Exception {
        byte[] file = PasswordKey.wrap(Encryption.generateSecretKey(256), PASSWORD);
        file[10] = 127;
        assertThrows(IllegalStateException.class, () -> PasswordKey.unwrap(file, PASSWORD));
        assertThrows(IllegalStateException.class, () -> PasswordKey.unwrap(new byte[20000], PASSWORD));
    }

    private Map<Path, byte[]> snapshot() throws Exception {
        Map<Path, byte[]> result = new HashMap<>();
        try (var paths = Files.walk(dir)) {
            for (Path p : paths.filter(Files::isRegularFile).toList()) result.put(p, Files.readAllBytes(p));
        }
        return result;
    }

    private void assertSnapshot(Map<Path, byte[]> before) throws Exception {
        Map<Path, byte[]> after = snapshot();
        assertEquals(before.keySet(), after.keySet());
        for (Path p : before.keySet()) assertArrayEquals(before.get(p), after.get(p), p.toString());
    }
}
