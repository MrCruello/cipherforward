CipherForward watches one or more IMAP mailboxes and forwards new mail as PGP/MIME, encrypted to an OpenPGP public key you choose. It supports OpenPGP v6 (RFC 9580) and post-quantum keys (RFC 9980).

| System | File |
|---|---|
| Windows 10/11 (64-bit), installer | `CipherForward-2.3.0.msi` |
| Windows 10/11 (64-bit), no installation | `CipherForward-windows-x64.zip` |
| Android 8.0 or newer | `cipherforward.apk` |
| Any system with Java 17 or newer | `cipherforward.jar` |

## New in 2.3

- **Show the original sender.** A new choice in *Options*, separately for each mailbox and off until you switch it on. The message list then shows, for example, "Anna Smith (anna@example.com)" instead of only your own address, and a reply goes to that person. Both mail providers can then read who wrote to you, and whoever you reply to sees your destination address. The text and attachments stay encrypted.

After the update, your mailboxes go on forwarding as before. Setup is described in the [README](https://github.com/MrCruello/cipherforward#readme).

## Known limits

- Tested against a local mail server, under Wine and on an Android emulator. That Proton Mail can read format C was confirmed with a real account.
- Erasing originals and showing the original sender were also confirmed with real mailboxes on Windows. The Android app of this version was tested on an emulator only.
- Some mail providers may distrust a foreign address in the sender's name. If forwarded mail lands in spam, switch *Show the original sender* off.
- Outlook.com and Microsoft 365 do not work, because they do not accept password logins. Gmail and similar services need an app password.
- Many mail programs, including GnuPG, cannot read RFC 9980 post-quantum messages yet.
- The sending and destination addresses, the time and a generic subject stay readable. If you choose so, the real subject and the original sender are readable, too.
- The Windows files are not signed, so Windows may show a warning.
- If you installed an earlier test build of the Android app, uninstall it first and set the app up again.

`SHA256SUMS.txt` contains the checksums. Licenses of the bundled libraries are in `THIRD-PARTY-LICENSES.txt`.
