# Releasing

Pushing a version tag makes GitHub build everything, sign the Android app and prepare a **draft** release. Nothing
is public until you publish the draft.

## Once: create the Android signing key

Android installs an update only if it is signed with the same key as the installed app. **If you lose the key or its
password, nobody can update the app any more**; every user has to uninstall it and start again. Anyone who gets both
can publish updates in your name.

1. On your own computer, outside this folder, create the key. `keytool` comes with Java. It asks for a password
   (use a long random one from a password manager) and a name; the name is visible in the app's certificate and may be
   a pseudonym.

       keytool -genkeypair -keystore cipherforward-release.p12 -storetype PKCS12 -alias cipherforward -keyalg RSA -keysize 4096 -validity 10950

2. Store the file and the password in two safe places, for example a password manager and an offline drive.
   GitHub does not count: secrets cannot be read back.

3. Write down the SHA-256 fingerprint that this prints. It is not secret.

       keytool -list -v -keystore cipherforward-release.p12

4. In the GitHub repository open *Settings*, *Environments*, *New environment* and name it `release`.
   - *Deployment branches and tags*: choose *Selected branches and tags* and add the **tag** rule `v*`.
   - *Required reviewers* (recommended): add yourself. The key is then used only after you approve each release.

5. In that environment add two *environment secrets*:
   - `ANDROID_KEYSTORE_PASSWORD`: the password
   - `ANDROID_KEYSTORE_BASE64`: the key file as text. To make it:

     Windows (PowerShell):

         [Convert]::ToBase64String([IO.File]::ReadAllBytes("$PWD\cipherforward-release.p12")) | Set-Content key.b64

     macOS or Linux:

         base64 < cipherforward-release.p12 > key.b64

     Paste the content of `key.b64`, then delete that file. It is as sensitive as the key itself.

Never commit the key, send it by email or paste it into a chat.

## Every version

1. Set the new `version` in `build.gradle` (three numbers, the last two below 100) and update `RELEASE-NOTES.md`.
   Commit, push, and wait for the build to pass.
2. Tag that commit with the same version and push the tag:

       git tag v2.1.0
       git push origin v2.1.0

3. If you set a reviewer, approve the waiting `release` job on the *Actions* page.
4. Compare the certificate fingerprint in the step *Sign the Android app* with the one you wrote down.
5. Open the draft under *Releases*, check it and publish it.

If the job fails because of a secret, correct the secret and choose *Re-run failed jobs*. Nothing has been published.
