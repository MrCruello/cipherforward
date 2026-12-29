CipherForward watches one or more IMAP mailboxes and forwards new mail as PGP/MIME, encrypted to an OpenPGP public key you choose. It supports OpenPGP v6 (RFC 9580) and post-quantum keys (RFC 9980).

| System | File |
|---|---|
| Windows 10/11 (64-bit), installer | `CipherForward-2.2.0.msi` |
| Windows 10/11 (64-bit), no installation | `CipherForward-windows-x64.zip` |
| Android 8.0 or newer | `cipherforward.apk` |
| Any system with Java 17 or newer | `cipherforward.jar` |

## New in 2.2

Two new choices in *Options*, separately for each mailbox. Both are off until you switch them on:

- **Erase the original after forwarding.** Move it to the trash, or delete it permanently. Only mail that was forwarded after you switched this on is erased, and only once your outgoing server has accepted the encrypted copy. *Move it to the trash* is the safer choice, because a copy that gets lost on the way can then still be replaced.
- **Keep the original subject.** The forwarded message shows the real subject, which both mail providers can then read. Everything else stays encrypted.

On Android, opening the app also switches the instant mode back on if the system had ended it.

After the update, your mailboxes go on forwarding as before. Setup is described in the [README](https://github.com/MrCruello/cipherforward#readme).

## Known limits

- Tested against a local mail server, under Wine and on an Android emulator. That Proton Mail can read format C was confirmed with a real account.
- Erasing originals was also confirmed with real mailboxes on Windows. The Android app of this version was tested on an emulator only.
- Outlook.com and Microsoft 365 do not work, because they do not accept password logins. Gmail and similar services need an app password.
- Many mail programs, including GnuPG, cannot read RFC 9980 post-quantum messages yet.
- The sending and destination addresses, the time and a generic subject (or the real one, if you choose so) stay readable.
- The Windows files are not signed, so Windows may show a warning.
- If you installed an earlier test build of the Android app, uninstall it first and set the app up again.

`SHA256SUMS.txt` contains the checksums. Licenses of the bundled libraries are in `THIRD-PARTY-LICENSES.txt`.
