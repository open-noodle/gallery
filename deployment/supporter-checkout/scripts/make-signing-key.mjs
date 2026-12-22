// Makes an Ed25519 signing key pair for the supporter checkout.
// Prints the private key (SIGNING_KEY secret, keep it out of git) and the public key for
// server/src/gallery/utils/supporter-key.ts SUPPORTER_PUBLIC_KEYS.
const pair = await crypto.subtle.generateKey({ name: "Ed25519" }, true, [
  "sign",
  "verify",
]);
const b64 = (buffer) => btoa(String.fromCodePoint(...new Uint8Array(buffer)));
console.log(
  `SIGNING_KEY (secret):  ${b64(await crypto.subtle.exportKey("pkcs8", pair.privateKey))}`,
);
console.log(
  `public key (for Gallery): ${b64(await crypto.subtle.exportKey("raw", pair.publicKey))}`,
);
