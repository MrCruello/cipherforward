# CipherForward

Watches a mailbox and forwards every new message to another address, encrypted as PGP/MIME (RFC 3156) to an
OpenPGP public key you choose. It supports OpenPGP v6 (RFC 9580) and post-quantum keys (RFC 9980), as well as
older v4 keys.

| Platform | File | How to run |
|---|---|---|
| Windows 10/11 (64-bit) | `CipherForward-windows-x64.zip` | Unpack anywhere, start `CipherForward.exe`. Java is included. |
| Android 8.0 or newer | `cipherforward.apk` | Copy to the phone and open it. Allow installing from this source. |
| Any system with Java 17+ | `cipherforward.jar` | `java -jar cipherforward.jar` |

The Windows program is not code-signed, so SmartScreen may warn the first time: choose *More info*, *Run anyway*.

## Set up

1. **Mailbox:** enter the address to watch and its password. Server names are filled in for Gmail, Fastmail,
   Yahoo, iCloud and GMX. Many providers require an *app password*; for Gmail turn on 2-Step Verification, then
   create one at <https://myaccount.google.com/apppasswords>.
2. **Key:** enter the destination address and import the recipient's **public** key. Compare the fingerprint.
3. Press **Send encrypted test message** and check that the recipient can read it.
4. Press **Start**. Only mail that arrives from then on is forwarded.

Microsoft accounts (Outlook.com, Hotmail, Microsoft 365) are not supported: they no longer accept passwords for
IMAP.

On Android, *Options* selects between a check about every 15 minutes and an almost instant mode with a permanent
notification. For the instant mode, also allow unrestricted battery use. Some manufacturers stop background apps
regardless; see <https://dontkillmyapp.com>.

## Without a window (servers)

Copy `desktop/cipherforward.conf.example`, edit it, then:

    java -jar cipherforward.jar --headless --config cipherforward.conf --test
    java -jar cipherforward.jar --headless --config cipherforward.conf

`--once` checks a single time and exits. Exit codes: 0 success, 1 runtime failure, 2 wrong configuration.

## What is protected

- Subject, sender, text and attachments are inside the encryption. Your own address, the destination, the time,
  the size and a generic subject stay visible.
- If the key is missing, expired, revoked or cannot encrypt, nothing is sent and the problem is shown.
- If a key offers post-quantum encryption, only that is used. *Refuse to send unless the key is post-quantum*
  makes it mandatory.
- Messages are encrypted but **not signed**: the recipient cannot prove that this app sent them.
- Connections require TLS with a valid certificate.
- The **original stays unencrypted** in the watched mailbox. Only the forwarded copy is protected.
- Passwords are protected by the Android Keystore or Windows DPAPI. On Linux and macOS they are in a file that
  only your user can read.

The recipient needs software that supports their key type. Many programs cannot read RFC 9980 messages yet; GnuPG
in particular uses a different, incompatible post-quantum format.

## Behaviour worth knowing

- A message is marked as done once the outgoing server accepts it. If the app is killed at that very moment, the
  message may be sent twice, but none is lost.
- Messages the server refuses are listed under *Activity*, where they can be retried.
- Use one device per mailbox. Two devices would each forward every message.
- Spam that lands in the watched folder is forwarded too. Watching another folder and using server-side rules
  lets you choose what is forwarded.

### If the recipient sees "BEGIN PGP MESSAGE"

CipherForward always sends PGP/MIME (RFC 3156), never inline PGP. A mail program that cannot decrypt a message may
show the encrypted text as if it were inline.

1. Compare the fingerprint in CipherForward with the one the recipient's mail program shows for that address. In
   Proton Mail, the key must belong to the destination address itself.
2. Look at the top `Content-Type` in the headers of the received message. It should be `multipart/encrypted`.
3. In the desktop app, *Activity*, *Save last sent message* saves the encrypted message exactly as it was sent
   (up to 1 MB, since the app was started). If it differs from what arrived, a mail server on the way changed it.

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
