# CipherForward

Watches one or more mailboxes and forwards every new message to another address, encrypted as PGP/MIME (RFC 3156) to
an OpenPGP public key you choose. It supports OpenPGP v6 (RFC 9580) and post-quantum keys (RFC 9980), as well as
older v4 keys.

| Platform | File | How to run |
|---|---|---|
| Windows 10/11 (64-bit) | `CipherForward-windows-x64.zip` | Unpack anywhere, start `CipherForward.exe`. Java is included. |
| Android 8.0 or newer | `cipherforward.apk` | Copy to the phone and open it. Allow installing from this source. |
| Any system with Java 17+ | `cipherforward.jar` | `java -jar cipherforward.jar` |

The Windows program is not code-signed, so SmartScreen may warn the first time: choose *More info*, *Run anyway*.

## Set up

The setup opens by itself and has four steps:

1. **Mailbox:** the address to watch and its password. Server names are filled in for Gmail, Fastmail, Yahoo, AOL,
   iCloud, GMX and WEB.DE. Many providers require an *app password*; for Gmail turn on 2-Step Verification, then create one at
   <https://myaccount.google.com/apppasswords>. The login is checked at once.
2. **Destination:** the address to forward to and its **public** key. You are warned if the key names another address.
   Compare the fingerprint. In Proton Mail on the web, export it under *Settings*, *All settings*, *Encryption and
   keys*, *Email encryption keys*.
3. **Which messages can you read?** Three harmless test messages are sent. Tick the ones you can read in the
   destination mailbox; the app uses the best of them.
4. **Start.** Only mail that arrives from then on is forwarded.

*Change setup* repeats these steps later, and *Options* holds everything else.

### Several mailboxes

*Add mailbox* opens the same four steps for another address, also at another provider. Destination, key and format are
filled in from the mailbox that is already there, so no new test is needed; you can also choose another destination.

- All mailboxes are watched at the same time. If one provider is unreachable or rejects the password, the others go on.
- On Windows and in Java, select a mailbox in the list and use the buttons below it. On Android, use *Manage*.
- *Remove* deletes the stored password, key and history of a mailbox. It never touches mail on the server.
- The destination cannot itself be a watched mailbox, because its mail would be forwarded again and again.

Microsoft accounts (Outlook.com, Hotmail, Microsoft 365) are not supported: they no longer accept passwords for
IMAP. A way around may be a forwarding rule at Microsoft to a mailbox that CipherForward watches; that first step is
not encrypted by CipherForward.

On Android, *Options* selects between a check about every 15 minutes and an almost instant mode with a permanent
notification. The choice applies to all mailboxes. For the instant mode, also allow unrestricted battery use. Some manufacturers stop background apps
regardless; see <https://dontkillmyapp.com>.

### What happens to the original

Normally the original stays where it is. In *Options* you can choose for each mailbox what happens to it after it was
forwarded: mark it as read, move it to a folder, **move it to the trash** or **delete it permanently**.

- Only mail that is forwarded after you switched this on is erased. Older mail, and mail that was skipped or could not
  be forwarded, stays.
- A message is erased once your outgoing server has accepted the encrypted copy. The app cannot see whether the copy
  reached the destination, so *Move it to the trash* is the safer choice: most providers keep the trash for some weeks.
- After *Delete it permanently*, the encrypted copy is the only one. If you lose your private key, the message is gone.
  Without *Attach the original as an unmodified .eml file*, most technical headers of the message are gone, too.
- If erasing fails, it is tried again at the next check. If the server cannot remove a single message safely or has
  no trash folder, the original stays and the activity list says so.
- Gmail keeps mail that programs delete in *All Mail*. The app therefore moves it to Gmail's trash first and deletes it
  there. For this, the trash must be visible to mail programs (*Show in IMAP* in Gmail's label settings).
- Providers may keep backups that no app can erase.

### The three formats

All are PGP/MIME (RFC 3156) and use the same key, the post-quantum one if there is one.

| | Encryption | Layout |
|---|---|---|
| A | newest: authenticated encryption of RFC 9580 (SEIPD v2, AES-256-OCB) | exactly as in RFC 3156 |
| B | like A | with a description and file name on each part, as in version 1 |
| C | widely supported: SEIPD v1, AES-256 | like A |

**C is the default**, also after an update from version 1. Proton Mail showed messages in formats A and B as `BEGIN PGP
MESSAGE` with a version 6 key, but could read C (tested in December 2026). For keys that do not announce support for
the newest encryption, A and B use the same encryption as C.

## Without a window (servers)

Copy `desktop/cipherforward.conf.example`, edit it (`forward.format` selects the format), then:

    java -jar cipherforward.jar --headless --config cipherforward.conf --test
    java -jar cipherforward.jar --headless --config cipherforward.conf

For several mailboxes, write one file for each and repeat `--config`. Each file needs its own `data.dir` and an
`imap.password-file`, because the password variable cannot serve several mailboxes:

    java -jar cipherforward.jar --headless --config gmail.conf --config yahoo.conf

`--once` checks a single time and exits. Exit codes: 0 success, 1 runtime failure, 2 wrong configuration.

## What is protected

- Subject, sender, text and attachments are inside the encryption. Your own address, the destination, the time,
  the size and a generic subject stay visible.
- With *Keep the original subject*, which is off by default and set for each mailbox, the real subject is visible as
  well. Both mail providers can read it.
- With *Show the original sender*, also off by default and set for each mailbox, the message list shows for example
  "Anna Smith (anna@example.com)". Both mail providers can read it. The technical sender stays your own address, because
  servers reject forged ones. A reply goes to the original sender, who then learns your destination address, and is
  normally not encrypted. As with every email, the shown sender can be forged.
- If the key is missing, expired, revoked or cannot encrypt, nothing is sent and the problem is shown.
- If a key offers post-quantum encryption, only that is used. *Refuse to send unless the key is post-quantum*
  makes it mandatory.
- Messages are encrypted but **not signed**: the recipient cannot prove that this app sent them.
- Connections require TLS with a valid certificate.
- The **original is not encrypted** and stays in the watched mailbox, unless you choose to erase it. Your provider has
  received it readable in any case.
- Passwords are protected by the Android Keystore or Windows DPAPI. On Linux and macOS they are in a file that
  only your user can read.

The recipient needs software that supports their key type. Many programs cannot read RFC 9980 messages yet; GnuPG
in particular uses a different, incompatible post-quantum format.

## Behaviour worth knowing

- A message is marked as done once the outgoing server accepts it. If the app is killed at that very moment, the
  message may be sent twice, but none is lost.
- Messages the server refuses are listed under *Activity*, where they can be retried.
- Use one device per mailbox. Two devices would each forward every message, or one would erase it before the other
  has seen it.
- Spam that lands in the watched folder is forwarded too. Watching another folder and using server-side rules
  lets you choose what is forwarded.

### If the recipient sees "BEGIN PGP MESSAGE"

Their mail program cannot decrypt the message; CipherForward never sends inline PGP.

1. Use *Change setup* and send the three test messages. If one is readable, tick it and finish the setup.
2. If none is readable, the public key probably belongs to another address, or its private key is not in that account.
   Export the public key again from the destination address itself.
3. To look for changes on the way, *Save last sent message* in the desktop app saves the encrypted message exactly as
   it was sent (up to 1 MB, since the app was started).

## Build

Needs JDK 21. The Android module is included when `ANDROID_HOME` is set.

    ./gradlew :core:test                 # tests, including the official RFC keys and messages
    ./gradlew :desktop:fatJar            # desktop/build/dist/cipherforward.jar
    ./gradlew :android:assembleDebug     # android/build/outputs/apk/debug
    ./gradlew :desktop:windowsZip -PwindowsJdk=/path/to/windows-jdk-21
    interop/run.sh                       # decrypts the output with Proton's libraries and GnuPG

`.github/workflows/build.yml` does all of this on GitHub and also produces a Windows `.msi` installer. For a version
tag it signs the Android app and prepares a draft release; see [RELEASING.md](RELEASING.md).

## License

[MIT](LICENSE). The libraries bundled in the built programs keep their own licenses, listed in
[THIRD-PARTY-LICENSES.txt](THIRD-PARTY-LICENSES.txt).
