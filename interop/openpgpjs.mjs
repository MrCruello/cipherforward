// Checks CipherForward output with OpenPGP.js, the library Proton maintains for browsers.
//   node openpgpjs.mjs generate <folder>
//   node openpgpjs.mjs decrypt <plain> <private key> <message> ...
import fs from 'node:fs';
import * as openpgp from 'openpgp';

const [mode, first, ...rest] = process.argv.slice(2);
if (mode === 'generate') {
  const kinds = {
    'js-v4-curve25519': { type: 'curve25519', config: { v6Keys: false } },
    'js-v6-curve25519': { type: 'curve25519', config: { v6Keys: true, aeadProtect: true } },
    'js-v6-pqc': { type: 'pqc', config: { v6Keys: true, aeadProtect: true } }
  };
  for (const [name, options] of Object.entries(kinds)) {
    const key = await openpgp.generateKey({ userIDs: [{ email: 'test@example.org' }], format: 'armored', ...options });
    fs.writeFileSync(`${first}/${name}.pub`, key.publicKey);
    fs.writeFileSync(`${first}/${name}.sec`, key.privateKey);
  }
} else {
  const plain = fs.readFileSync(first);
  for (let i = 0; i < rest.length; i += 2) {
    try {
      const decryptionKeys = await openpgp.readPrivateKey({ armoredKey: fs.readFileSync(rest[i], 'utf8') });
      const message = await openpgp.readMessage({ armoredMessage: fs.readFileSync(rest[i + 1], 'utf8') });
      const { data } = await openpgp.decrypt({ message, decryptionKeys, format: 'binary' });
      if (!Buffer.from(data).equals(plain)) throw new Error('content differs');
      console.log('ok  ', rest[i]);
    } catch (e) {
      console.log('FAIL', rest[i], e.message);
      process.exitCode = 1;
    }
  }
}
