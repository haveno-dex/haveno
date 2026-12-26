# Application encryption

Haveno encrypts its key files, its stores and parts of its trade messages itself, apart from Tor and
from Monero's wallet encryption. This document describes the current formats, how an account of an
earlier version is brought to them, and what is left for a later release. It addresses the ECB and key
reuse problem in [#2344](https://github.com/haveno-dex/haveno/issues/2344) and the password guessing
concern in [#1161](https://github.com/haveno-dex/haveno/issues/1161).

The account keeps its 256-bit master key, its RSA encryption key and its DSA signing key. Offers,
contracts, payment account ciphertexts of running trades and peer identities keep their meaning.

## Authenticated envelope

`AuthenticatedEncryption` uses AES-256-GCM with a 128-bit tag. Each envelope gets its own 32-byte
random HKDF salt and 12-byte random nonce. HKDF-SHA256 derives the AES key of the envelope from the
supplied key, and the purpose of the envelope is bound in both the HKDF info and the associated data.

| Field | Bytes |
| --- | ---: |
| Format magic, hex `48564e0080454e43` | 8 |
| Version, `02` | 1 |
| HKDF salt | 32 |
| GCM nonce | 12 |
| Ciphertext | plaintext length |
| GCM tag | 16 |

The HKDF info is ASCII `Haveno encryption v2 AES-256-GCM`, followed by the four-byte big-endian length
of the UTF-8 purpose and the purpose. The associated data is the complete 53-byte header followed by
the same length and purpose. The purposes are:

- `identity/sig.key` and `identity/enc.key` for the private key files;
- `account-master-key/argon2id-v13-m65536-t3-p4` for the master key wrapped under the password;
- `retained-account-key` for retained copies of account key wrappers;
- `store/<file name>` for a store and `append-log` for a record of an append log;
- `p2p-message` and `payment-account` for the two network payloads.

A recognised envelope with an unsupported version, another purpose, a failed tag or a truncation
fails. It is never passed to the reader of an earlier format. Data without the magic is read in the
format of earlier versions: AES in ECB mode over the payload and an appended HMAC-SHA256, without the
HMAC for the payment account payload, whose hash the contract holds, or without encryption where an
earlier version stored it so.

Readers of byte arrays authenticate before returning plaintext. A store is read in two passes with
bounded memory: the first authenticates the whole file, the second parses it and authenticates what
it parsed to the end of the file before the result is used.

The envelope does not prevent the rollback, deletion or replacement of a whole file or profile with
an older one.

## Account keys

`keys/sym.key` holds the master key wrapped under the account password. Its header is ASCII
`HAVENOKEY`, version byte `02`, profile byte `01` and a 16-byte random Argon2 salt, followed by an
envelope of the 32-byte master key: 128 bytes in all. The profile is fixed: Argon2id v1.3 with 65,536
KiB of memory, three passes and four lanes, the memory constrained recommendation of
[RFC 9106](https://www.rfc-editor.org/rfc/rfc9106.html). The reader accepts only this profile and
this length before it runs the KDF, so a file cannot request memory or iterations. Another profile
needs a new profile byte and a reader for it. An unset password derives from the empty string and
protects nothing from someone who holds the files.

`keys/sig.key` and `keys/enc.key` are envelopes under the master key.

An account of an earlier version has a PKCS#12 wrapper `keys/sym.p12` and private key files in the
earlier format. It is migrated after a login has opened the wrapper and both private keys:

1. Each private key file is copied to its backup folder and rewritten as an envelope. From then on an
   earlier version cannot load the keys, so it cannot open the account.
2. `sym.key` is written under the same password.
3. `sym.key` is checked and backed up, and then `sym.p12` is replaced by a guard. A `sym.p12` which
   the password does not open is first copied to the retained copies of step 4.
4. PKCS#12 copies in `keys/backup/backups_sym_p12/` are removed when they hold this master key under
   a known password. Any other copy is kept, encrypted under the master key, in
   `keys/backup/retained_sym_p12/`.

Each file is replaced by a flushed temporary file and an atomic rename. A failure at any step leaves
the login successful and the account readable, and the next login continues the migration. The backup
and cleanup of the wrapper which is current are attempted at every login, whether or not the migration
succeeded. A password change and the recovery tool do step 1 before they write `sym.key`, so `sym.key`
never exists while an earlier version can open the account. Once `sym.key` exists it decides the
password: a failed authentication never falls back to `sym.p12`.

The guard is a PKCS#12 file with an unrelated key under a discarded password, the same in every
installation. An earlier version of Haveno finds it in place of the wrapper, asks for the password
and rejects every password, instead of treating the directory as incomplete or new. An earlier version
cannot open a migrated account. To go back, restore a complete backup of the application data
directory made before the update.

Apart from the keys, the desktop application and the daemon record their version in the `version` file
of the data directory during startup, and a version which finds a later version there when it starts
does not read the stores. This is what keeps an earlier version from misreading stores of the current
format while the migration of the keys has not finished. It does not cover seed and statistics nodes,
local networks, the recovery tool, a first start which ended before the file was written, a `version`
file which could not be written, or an earlier version which was started before and still waits for
its password: there an earlier version which still opens the account can move stores of the current
format to `backup_of_corrupted_data`.

A guard without `sym.key` is an incomplete account: Haveno refuses to create keys over it, and the
recovery tool restores the wrapper from a backup in `keys/backup/backups_sym_key/` if there is one.
Backups are made at login and at a password change, so an account which has had neither since its
creation has none. Password changes, their backups and the recovery tool work as described in
[password-recovery.md](password-recovery.md).

## Stores and logs

A store is written as one envelope bound to its file name, and a record of the closed trade log as
one envelope. Files of an earlier version stay readable and are not rewritten at startup: a store
takes the current format when it is next saved, which for the stores saved at every shutdown is at the
latest the next one, and a record of the closed trade log when the log is next rewritten. New records
are appended in the current format after the earlier ones.

Because the file name is authenticated, a backup of a store is restored under the store's original
file name. Rolling backups and quarantined copies made before the update keep the earlier format
until they rotate out or are removed.

Not changed: the passwords of stored Monero node connections keep their inner layer under the account
password inside the `EncryptedConnectionList` store, which itself is an envelope. Monero wallet files,
the Tor transport and mobile notifications are outside this scheme.

## Network

Two payloads are encrypted with a symmetric key: the body of a sealed message, under a key encrypted
to the recipient, and the payment account payload a trader sends with the contract signature, under a
key revealed later in the trade.

`Version.NETWORK_ENCRYPTION_VERSION` selects what is sent. It is `1` in this release: both payloads
are sent in the earlier format, and both formats are read, so peers of the previous version are
unaffected. The signature over the ciphertext of a sealed message and the hash of the payment account
payload in the contract are verified for both formats.

Setting it to `2` sends envelopes. That is for a later release, once every peer runs a version which
reads them, including the peers of running trades and disputes and the recipients of mailbox
messages. The readers of the earlier format stay for payloads of trades which began before.
