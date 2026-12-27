/*
 * This file is part of Bisq.
 *
 * Bisq is free software: you can redistribute it and/or modify it
 * under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or (at
 * your option) any later version.
 *
 * Bisq is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE. See the GNU Affero General Public
 * License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with Bisq. If not, see <http://www.gnu.org/licenses/>.
 */

package haveno.common.crypto;

import com.google.inject.Inject;
import com.google.inject.Singleton;
import com.google.inject.name.Named;
import haveno.common.config.Config;
import haveno.common.file.FileUtil;
import haveno.common.util.Utilities;
import static haveno.common.util.Preconditions.checkDir;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.LinkOption;
import java.security.Key;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyStore;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.UnrecoverableKeyException;
import java.security.interfaces.DSAParams;
import java.security.interfaces.DSAPrivateKey;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.spec.DSAPublicKeySpec;
import java.security.spec.InvalidKeySpecException;
import java.security.spec.KeySpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import javax.crypto.SecretKey;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * KeyStorage saves a symmetric key wrapped under the account password with Argon2id.
 * The symmetric key is used to encrypt and decrypt other keys in the key ring and other types of persistence.
 */
@Singleton
public class KeyStorage {

    private static final Logger log = LoggerFactory.getLogger(KeyStorage.class);

    public enum KeyEntry {
        SYM_ENCRYPTION("sym.key", Encryption.SYM_KEY_ALGO, "sym"), // symmetric encryption for persistence
        MSG_SIGNATURE("sig.key", Sig.KEY_ALGO, "sig"),
        MSG_ENCRYPTION("enc.key", Encryption.ASYM_KEY_ALGO, "enc");

        private final String fileName;
        private final String algorithm;
        private final String alias;

        KeyEntry(String fileName, String algorithm, String alias) {
            this.fileName = fileName;
            this.algorithm = algorithm;
            this.alias = alias;
        }

        public String getFileName() {
            return fileName;
        }

        public String getAlgorithm() {
            return algorithm;
        }

        public String getAlias() {
             return alias;
        }

        @NotNull
        @Override
        public String toString() {
            return "Key{" +
                    "fileName='" + fileName + '\'' +
                    ", algorithm='" + algorithm + '\'' +
                    '}';
        }
    }

    // PKCS#12 wrapper of earlier versions, replaced after migration by a guard which no password opens,
    // so an earlier version asks for a password instead of treating the account as new or incomplete
    private static final String LEGACY_KEY_FILE = "sym.p12";
    private static final byte[] MIGRATION_GUARD = loadMigrationGuard();
    private static final String RETAINED_KEY_CONTEXT = "retained-account-key";

    private final File storageDir;

    @Inject
    public KeyStorage(@Named(Config.KEY_STORAGE_DIR) File storageDir) {
        this.storageDir = checkDir(storageDir);
        setStoragePermissions();
    }

    private void setStoragePermissions() {
        FileUtil.setOwnerOnlyPermissions(storageDir.toPath());
        for (KeyEntry keyEntry : KeyEntry.values()) {
            Path path = storageDir.toPath().resolve(keyEntry.getFileName());
            if (Files.exists(path)) FileUtil.setOwnerOnlyPermissions(path);
        }
        Path legacy = getPath(LEGACY_KEY_FILE);
        if (Files.exists(legacy)) FileUtil.setOwnerOnlyPermissions(legacy);
    }

    private static byte[] loadMigrationGuard() {
        try (InputStream in = KeyStorage.class.getResourceAsStream("migration-guard.p12")) {
            return in.readAllBytes();
        } catch (IOException | NullPointerException e) {
            throw new IllegalStateException("Could not read key migration guard resource", e);
        }
    }

    public boolean allKeyFilesExist() {
        return fileExists(KeyEntry.MSG_SIGNATURE) && fileExists(KeyEntry.MSG_ENCRYPTION) && Files.exists(getAccountKeyPath());
    }

    private Path getPath(String fileName) {
        return storageDir.toPath().resolve(fileName);
    }

    // the wrapper of an earlier version holds the account key until the account is migrated
    private Path getAccountKeyPath() {
        Path path = getPath(KeyEntry.SYM_ENCRYPTION.getFileName());
        Path legacy = getPath(LEGACY_KEY_FILE);
        return Files.exists(path) || isMigrationGuard(legacy) ? path : legacy;
    }

    private static boolean isMigrationGuard(Path path) {
        try {
            return Arrays.equals(MIGRATION_GUARD, Files.readAllBytes(path));
        } catch (IOException e) {
            return false;
        }
    }

    public boolean hasAccountFiles() {
        for (String name : new String[] {"sig.key", "enc.key", "sym.key", LEGACY_KEY_FILE, "backup"}) {
            if (new File(storageDir, name).exists()) return true;
        }
        return false;
    }

    public void checkKeyFiles() {
        if (!allKeyFilesExist()) throw new IllegalStateException("Account key files are incomplete. Restore a complete backup; existing files have been preserved.");
    }

    private boolean fileExists(KeyEntry keyEntry) {
        return new File(storageDir + "/" + keyEntry.getFileName()).exists();
    }

    private byte[] loadKeyBytes(KeyEntry keyEntry, SecretKey secretKey) {
        try {
            return AuthenticatedEncryption.decryptOrLegacy(Files.readAllBytes(getPath(keyEntry.getFileName())), secretKey, getKeyContext(keyEntry));
        } catch (IOException | CryptoException e) {
            log.error("Could not load key " + keyEntry.toString(), e.getMessage());
            throw new RuntimeException("Could not load key " + keyEntry.toString(), e);
        }
    }

    private static String getKeyContext(KeyEntry keyEntry) {
        return "identity/" + keyEntry.getFileName();
    }

    /**
     * Loads the public private KeyPair from a key file.
     *
     * @param keyEntry   The key entry that defines the public private key
     * @param secretKey  The symmetric key that protects the key entry file
     */
    public KeyPair loadKeyPair(KeyEntry keyEntry, SecretKey secretKey) {
        try {
            KeyFactory keyFactory = KeyFactory.getInstance(keyEntry.getAlgorithm());
            byte[] encodedPrivateKey = loadKeyBytes(keyEntry, secretKey);
            PKCS8EncodedKeySpec privateKeySpec = new PKCS8EncodedKeySpec(encodedPrivateKey);
            PrivateKey privateKey = keyFactory.generatePrivate(privateKeySpec);
            PublicKey publicKey;
            if (privateKey instanceof RSAPrivateCrtKey) {
                RSAPrivateCrtKey rsaPrivateKey = (RSAPrivateCrtKey) privateKey;
                RSAPublicKeySpec publicKeySpec = new RSAPublicKeySpec(rsaPrivateKey.getModulus(), rsaPrivateKey.getPublicExponent());
                publicKey = keyFactory.generatePublic(publicKeySpec);
            } else if (privateKey instanceof DSAPrivateKey) {
                DSAPrivateKey dsaPrivateKey = (DSAPrivateKey) privateKey;
                DSAParams dsaParams = dsaPrivateKey.getParams();
                BigInteger p = dsaParams.getP();
                BigInteger q = dsaParams.getQ();
                BigInteger g = dsaParams.getG();
                BigInteger y = g.modPow(dsaPrivateKey.getX(), p);
                KeySpec publicKeySpec = new DSAPublicKeySpec(y, p, q, g);
                publicKey = keyFactory.generatePublic(publicKeySpec);
            } else {
                throw new RuntimeException("Unsupported key algo" + keyEntry.getAlgorithm());
            }
            return new KeyPair(publicKey, privateKey);
        } catch (NoSuchAlgorithmException | InvalidKeySpecException e) {
            log.error("Could not load key " + keyEntry.toString(), e);
            throw new RuntimeException("Could not load key " + keyEntry.toString(), e);
        }
    }

    /**
     * Loads the password protected symmetric secret key for this key ring.
     *
     * @param keyEntry The key entry that defines the symmetric key
     * @param password Optional password that protects the key
     */
    public SecretKey loadSecretKey(KeyEntry keyEntry, String password) throws IncorrectPasswordException {
        return loadSecretKey(getAccountKeyPath(), password);
    }

    // verify without creating or pruning backups
    public void verifyPassword(SecretKey expected, String password) throws IncorrectPasswordException {
        if (!expected.equals(loadSecretKey(KeyEntry.SYM_ENCRYPTION, password))) {
            throw new IllegalStateException("Account master key does not match the key on disk");
        }
    }

    private SecretKey loadSecretKey(Path path, String password) throws IncorrectPasswordException {
        try {
            return loadSecretKey(Files.readAllBytes(path), path, password);
        } catch (IOException e) {
            log.error("Could not load key " + path.getFileName(), e);
            throw new RuntimeException("Could not load key " + path.getFileName(), e);
        }
    }

    // opens the bytes of a wrapper which were read from the path
    private SecretKey loadSecretKey(byte[] bytes, Path path, String password) throws IncorrectPasswordException {
        char[] passwordChars = password == null ? new char[0] : password.toCharArray();
        try {
            if (PasswordKey.isWrapped(bytes)) return PasswordKey.unwrap(bytes, password);

            // PKCS#12 wrapper of an earlier version
            KeyStore keyStore = KeyStore.getInstance("PKCS12");
            keyStore.load(new ByteArrayInputStream(bytes), passwordChars);

            Key key = keyStore.getKey(KeyEntry.SYM_ENCRYPTION.getAlias(), passwordChars);
            return (SecretKey) key;
        } catch (IncorrectPasswordException e) {
            throw e;
        } catch (UnrecoverableKeyException e) { // null password when password is required
            throw new IncorrectPasswordException("Incorrect password");
        } catch (IOException e) { // incorrect password
            if (e.getCause() instanceof UnrecoverableKeyException) {
                throw new IncorrectPasswordException("Incorrect password");
            } else {
                log.error("Could not load key " + path.getFileName(), e);
                throw new RuntimeException("Could not load key " + path.getFileName(), e);
            }
        } catch (Exception e) {
            log.error("Could not load key " + path.getFileName(), e);
            throw new RuntimeException("Could not load key " + path.getFileName(), e);
        } finally {
            Arrays.fill(passwordChars, '\0');
        }
    }

    /**
     * Saves the key ring to the key storage directory.
     *
     * @param keyRing  The key ring
     * @param password Optional password
     */
    public void saveKeyRing(KeyRing keyRing, String password) {
        if (!storageDir.exists())
            //noinspection ResultOfMethodCallIgnored
            storageDir.mkdirs();
        setStoragePermissions();

        SecretKey symmetric = keyRing.getSymmetricKey();
        try {
            // password protect the symmetric key
            FileUtil.writeAtomically(getPath(KeyEntry.SYM_ENCRYPTION.getFileName()), wrapSecretKey(symmetric, password));
            FileUtil.writeAtomically(getPath(LEGACY_KEY_FILE), MIGRATION_GUARD);

            // use symmetric encryption to encrypt the key pairs
            saveKey(keyRing.getSignatureKeyPair().getPrivate().getEncoded(), KeyEntry.MSG_SIGNATURE, symmetric);
            saveKey(keyRing.getEncryptionKeyPair().getPrivate().getEncoded(), KeyEntry.MSG_ENCRYPTION, symmetric);
        } catch (IOException | CryptoException e) {
            log.error("Could not save keys", e);
            throw new RuntimeException("Could not save keys", e);
        }
    }

    // validate both passwords and serialize the replacement before any wallet is changed
    public byte[] preparePasswordChange(String oldPassword, String newPassword) {
        if (newPassword != null && newPassword.codePoints().anyMatch(cp -> cp > 127)) {
            throw new IllegalArgumentException("Password must be ASCII.");
        }
        try {
            SecretKey key = loadSecretKey(KeyEntry.SYM_ENCRYPTION, oldPassword);
            migratePrivateKeys(key);
            byte[] replacement = wrapSecretKey(key, newPassword);
            backupAccountKey(); // preserve a durable copy before any wallet password is changed
            return replacement;
        } catch (Exception e) {
            throw new IllegalStateException("Could not prepare account password change", e);
        }
    }

    // only the symmetric key's wrapping password changes; the private key files remain valid
    public void commitPasswordChange(byte[] keyStore) {
        try {
            FileUtil.writeAtomically(new File(storageDir, KeyEntry.SYM_ENCRYPTION.getFileName()).toPath(), keyStore);
        } catch (IOException e) {
            throw new IllegalStateException("Could not save account key", e);
        }
    }

    // keep a current backup before removing readable copies protected by superseded passwords
    public void finishPasswordChange(KeyRing keyRing, String password, List<String> candidates) {
        List<String> passwords = new ArrayList<>(candidates);
        if (!passwords.contains(password)) passwords.add(password);
        if (!passwords.contains(null)) passwords.add(null); // older builds may have left an unprotected wrapper
        try {
            Path current = getAccountKeyPath();
            SecretKey expected = keyRing.getSymmetricKey();
            // the bytes which are verified are those compared with the new backup and with the other copies
            byte[] wrapper = Files.readAllBytes(current);
            if (!expected.equals(loadSecretKey(wrapper, current, password))) throw new IOException("Current account key could not be verified");
            FileUtil.syncFileAndDirectory(current);
            Path saved = backupAccountKey();
            if (!Arrays.equals(wrapper, Files.readAllBytes(saved))) throw new IOException("Account-key backup could not be verified");

            // the wrapper of an earlier version gives way to the guard once the current one has a flushed backup
            Path legacy = getPath(LEGACY_KEY_FILE);
            if (!current.equals(legacy) && !isMigrationGuard(legacy)) {
                if (Files.exists(legacy) && !matchesKey(legacy, passwords, expected)) retainAccountKey(legacy, expected);
                FileUtil.writeAtomically(legacy, MIGRATION_GUARD);
            }

            // keep copies of the current wrapper, remove other wrappers of this key and protect the rest
            List<Path> currentBackups = new ArrayList<>();
            List<Path> others = getTemporaryAccountKeys();
            for (Path backup : getAccountKeyBackups()) {
                if (backup.equals(saved)) continue;
                (Arrays.equals(wrapper, Files.readAllBytes(backup)) ? currentBackups : others).add(backup);
            }
            for (Path copy : others) {
                if (!matchesKey(copy, passwords, expected)) retainAccountKey(copy, expected);
                Files.delete(copy);
                FileUtil.syncDirectory(copy.getParent());
            }
            // prune only verified copies after a successful unlock or change and a flushed replacement backup
            currentBackups.sort(Comparator.comparing(path -> path.getFileName().toString()));
            for (int i = 0; i < currentBackups.size() - 19; i++) Files.delete(currentBackups.get(i));
            FileUtil.syncDirectory(saved.getParent());
            FileUtil.syncDirectory(storageDir.toPath());
        } catch (IOException | IncorrectPasswordException e) {
            throw new IllegalStateException("Could not update account-key backups after the password change", e);
        }
    }

    private Path backupAccountKey() throws IOException {
        Path current = getAccountKeyPath();
        String name = current.getFileName().toString();
        Path backups = Files.createDirectories(getPath("backup/backups_" + name.replace(".", "_")));
        Path saved = backups.resolve(System.currentTimeMillis() + "_" + UUID.randomUUID() + "_" + name);
        FileUtil.writeAtomically(saved, Files.readAllBytes(current));
        FileUtil.syncDirectory(backups.getParent());
        FileUtil.syncDirectory(storageDir.toPath());
        return saved;
    }

    // backups of the current wrapper and of the one of earlier versions, without temporary files
    private List<Path> getAccountKeyBackups() {
        List<Path> backups = new ArrayList<>();
        for (String name : List.of(KeyEntry.SYM_ENCRYPTION.getFileName(), LEGACY_KEY_FILE)) {
            for (File backup : FileUtil.getBackupFiles(storageDir, name)) {
                Path path = backup.toPath();
                if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) && !isTemporaryAccountKey(path)) backups.add(path);
            }
        }
        return backups;
    }

    private List<Path> getTemporaryAccountKeys() throws IOException {
        List<Path> copies = new ArrayList<>();
        for (Path directory : List.of(storageDir.toPath(), getPath("backup/backups_sym_key"), getPath("backup/backups_sym_p12"))) {
            if (!Files.isDirectory(directory)) continue;
            try (var files = Files.list(directory)) {
                copies.addAll(files.filter(KeyStorage::isTemporaryAccountKey)
                        .filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)).toList());
            }
        }
        return copies;
    }

    private static boolean isTemporaryAccountKey(Path path) {
        String name = path.getFileName().toString();
        return name.endsWith(".tmp") && (name.startsWith(".haveno-write-")
                || (name.startsWith(".") && (name.contains("sym.key.haveno-write-") || name.contains("sym.p12.haveno-write-"))));
    }

    // even an unreadable wrapper can contain recoverable keys under a previous or empty password
    private void retainAccountKey(Path original, SecretKey key) throws IOException {
        byte[] bytes = Files.readAllBytes(original);
        Path directory = Files.createDirectories(storageDir.toPath().resolve("backup/retained_sym_p12"));
        String name = Utilities.encodeToHex(Hash.getSha256Hash(bytes)) + "_" + original.getFileName() + ".enc";
        Path retained = directory.resolve(name);
        try {
            FileUtil.writeAtomically(retained, AuthenticatedEncryption.encrypt(bytes, key, RETAINED_KEY_CONTEXT));
            if (!Arrays.equals(bytes, AuthenticatedEncryption.decryptOrLegacy(Files.readAllBytes(retained), key, RETAINED_KEY_CONTEXT))) {
                throw new IOException("Retained account-key copy could not be verified");
            }
        } catch (CryptoException e) {
            throw new IOException("Could not protect retained account-key copy", e);
        }
        FileUtil.syncDirectory(directory.getParent());
        FileUtil.syncDirectory(storageDir.toPath());
    }

    // export exact original bytes to a new directory without changing the account or retained copies
    public void exportRetainedAccountKeys(String password, Path outputDir) throws IOException, IncorrectPasswordException {
        SecretKey key = loadSecretKey(KeyEntry.SYM_ENCRYPTION, password);
        Path directory = storageDir.toPath().resolve("backup/retained_sym_p12");
        if (!Files.isDirectory(directory)) throw new IOException("No retained account-key copies are available");
        Files.createDirectory(outputDir);
        try (var copies = Files.list(directory)) {
            for (Path copy : copies.filter(path -> path.getFileName().toString().endsWith(".enc"))
                    .filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)).toList()) {
                String name = copy.getFileName().toString();
                try {
                    byte[] bytes = AuthenticatedEncryption.decryptOrLegacy(Files.readAllBytes(copy), key, RETAINED_KEY_CONTEXT);
                    FileUtil.writeAtomically(outputDir.resolve(name.substring(0, name.length() - ".enc".length())), bytes);
                } catch (CryptoException e) {
                    throw new IOException("Could not decrypt retained account-key copy " + name, e);
                }
            }
        }
    }

    public void cleanupAfterUnlock(KeyRing keyRing, String password) {
        try {
            migratePrivateKeys(keyRing.getSymmetricKey());
            if (!Files.exists(getPath(KeyEntry.SYM_ENCRYPTION.getFileName()))) commitPasswordChange(wrapSecretKey(keyRing.getSymmetricKey(), password));
        } catch (Exception e) {
            log.warn("Could not migrate the account keys of an earlier version; the next login retries", e);
        }
        try {
            finishPasswordChange(keyRing, password, Arrays.asList(password, null));
            // refresh private-key backups only after both keys have been authenticated successfully
            for (KeyEntry entry : List.of(KeyEntry.MSG_SIGNATURE, KeyEntry.MSG_ENCRYPTION)) {
                FileUtil.syncFileAndDirectory(new File(storageDir, entry.getFileName()).toPath());
                if (!FileUtil.rollingBackup(storageDir, entry.getFileName(), 20)) throw new IOException("Could not back up " + entry.getFileName());
            }
        } catch (Exception e) {
            log.warn("Could not refresh account-key backups; use password recovery to retry cleanup", e);
        }
    }

    // rewrites the private key files of an earlier version before any sym.key is written: that version
    // cannot load them, so it cannot open the account and change the password behind sym.key
    private void migratePrivateKeys(SecretKey key) throws IOException {
        for (KeyEntry entry : List.of(KeyEntry.MSG_SIGNATURE, KeyEntry.MSG_ENCRYPTION)) {
            byte[] encrypted = Files.readAllBytes(getPath(entry.getFileName()));
            if (AuthenticatedEncryption.isEnvelope(encrypted)) continue;
            if (!FileUtil.rollingBackup(storageDir, entry.getFileName(), 20)) throw new IOException("Could not back up " + entry.getFileName());
            try {
                saveKey(Encryption.decryptPayloadWithHmac(encrypted, key), entry, key);
            } catch (CryptoException e) {
                throw new IOException("Could not rewrite " + entry.getFileName(), e);
            }
        }
    }

    // recovery may restore a damaged wrapper only from a key that authenticates both account private-key files
    public void recoverAccountKey(String password, List<String> candidates) throws IncorrectPasswordException, IOException {
        if (!fileExists(KeyEntry.MSG_SIGNATURE) || !fileExists(KeyEntry.MSG_ENCRYPTION)) {
            throw new IOException("Account private-key files are incomplete. Restore a complete backup");
        }
        Path current = getAccountKeyPath();
        if (readAccountKey(current, password) != null) return;
        // a readable authoritative wrapper still determines the current account password
        for (String candidate : candidates) {
            if (readAccountKey(current, candidate) != null) {
                throw new IncorrectPasswordException("Use the password that opens the current account key");
            }
        }
        List<Path> copies = getAccountKeyBackups();
        copies.addAll(getTemporaryAccountKeys());
        copies.add(getPath(LEGACY_KEY_FILE)); // holds the key until a migration has finished
        for (Path copy : copies) {
            for (String candidate : candidates) {
                SecretKey key = readAccountKey(copy, candidate);
                if (key == null) continue;
                byte[] replacement = wrapSecretKey(key, password);
                if (Files.exists(current)) backupAccountKey(); // retain the unreadable original
                migratePrivateKeys(key);
                commitPasswordChange(replacement);
                return;
            }
        }
        throw new IOException("No readable account-key copy matches this account. Keep all files and restore a complete readable backup");
    }

    private SecretKey readAccountKey(Path path, String password) {
        try {
            SecretKey key = loadSecretKey(path, password);
            loadKeyBytes(KeyEntry.MSG_SIGNATURE, key);
            loadKeyBytes(KeyEntry.MSG_ENCRYPTION, key);
            return key;
        } catch (Exception e) {
            return null;
        }
    }

    private byte[] wrapSecretKey(SecretKey key, String password) {
        // printable ASCII only, as the PKCS#12 wrapper of earlier versions required
        if (password != null && password.codePoints().anyMatch(cp -> cp < 32 || cp > 126)) throw new IllegalArgumentException("Password must be ASCII.");
        try {
            return PasswordKey.wrap(key, password);
        } catch (CryptoException e) {
            throw new IllegalStateException("Could not restore account key", e);
        }
    }

    private boolean matchesKey(Path path, String password, SecretKey expected) {
        try {
            return expected.equals(loadSecretKey(path, password));
        } catch (Exception e) {
            return false;
        }
    }

    private boolean matchesKey(Path path, List<String> passwords, SecretKey expected) {
        return passwords.stream().anyMatch(password -> matchesKey(path, password, expected));
    }

    // saves a private key in PKCS#8, encrypted with the symmetric key
    private void saveKey(byte[] keyBytes, KeyEntry keyEntry, SecretKey secretKey) throws IOException, CryptoException {
        FileUtil.writeAtomically(getPath(keyEntry.getFileName()), AuthenticatedEncryption.encrypt(keyBytes, secretKey, getKeyContext(keyEntry)));
    }
}
