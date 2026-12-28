CipherForward watches an IMAP mailbox and forwards new mail as PGP/MIME, encrypted to an OpenPGP public key you choose. It supports OpenPGP v6 (RFC 9580) and post-quantum keys (RFC 9980).

| System | File |
|---|---|
| Windows 10/11 (64-bit), installer | `CipherForward-1.0.1.msi` |
| Windows 10/11 (64-bit), no installation | `CipherForward-windows-x64.zip` |
| Android 8.0 or newer | `cipherforward.apk` |
| Any system with Java 17 or newer | `cipherforward.jar` |

Setup is described in the [README](https://github.com/MrCruello/cipherforward#readme). Send the encrypted test message and check that the recipient can decrypt it before you start forwarding.

## Known limits

- This first version was tested against a local mail server, under Wine and on an Android emulator. It has not yet been tried with a public mail provider, on a physical phone, or as an installed program on a Windows PC.
- Outlook.com and Microsoft 365 do not work, because they do not accept password logins. Gmail and similar services need an app password.
- Many mail programs, including GnuPG, cannot read RFC 9980 post-quantum messages yet.
- The sending and destination addresses, the time and a generic subject stay readable.
- The Windows files are not signed, so Windows may show a warning.
- If you installed an earlier test build of the Android app, uninstall it first and set the app up again.

`SHA256SUMS.txt` contains the checksums. Licenses of the bundled libraries are in `THIRD-PARTY-LICENSES.txt`.
