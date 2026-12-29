CipherForward watches one or more IMAP mailboxes and forwards new mail as PGP/MIME, encrypted to an OpenPGP public key you choose. It supports OpenPGP v6 (RFC 9580) and post-quantum keys (RFC 9980).

| System | File |
|---|---|
| Windows 10/11 (64-bit), installer | `CipherForward-2.1.0.msi` |
| Windows 10/11 (64-bit), no installation | `CipherForward-windows-x64.zip` |
| Android 8.0 or newer | `cipherforward.apk` |
| Any system with Java 17 or newer | `cipherforward.jar` |

## New in 2.1

- **Several mailboxes at the same time**, also from different providers. *Add mailbox* starts with the destination, key and format you already use.
- Each mailbox can be changed, stopped and removed on its own. A problem with one does not stop the others.
- When you replace the key of one mailbox, the app offers to use it for the others with the same destination.
- Without a window, `--config` can be repeated.
- Server names are filled in for AOL, WEB.DE and German GMX addresses as well.

After the update, your existing mailbox is the first in the list and goes on forwarding. Encryption and message format have not changed. Setup is described in the [README](https://github.com/MrCruello/cipherforward#readme).

## Known limits

- Tested against a local mail server, under Wine and on an Android emulator. That Proton Mail can read format C was confirmed with a real account.
- Outlook.com and Microsoft 365 do not work, because they do not accept password logins. Gmail and similar services need an app password.
- Many mail programs, including GnuPG, cannot read RFC 9980 post-quantum messages yet.
- The sending and destination addresses, the time and a generic subject stay readable.
- The Windows files are not signed, so Windows may show a warning.
- If you installed an earlier test build of the Android app, uninstall it first and set the app up again.

`SHA256SUMS.txt` contains the checksums. Licenses of the bundled libraries are in `THIRD-PARTY-LICENSES.txt`.
