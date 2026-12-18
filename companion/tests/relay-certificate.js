"use strict";

const crypto = require("node:crypto");
const { forge } = require("../plugins/android/lan-deps");
const { host } = require("../relay/server");

function relayCertificate() {
  const names = [{ name: "commonName", value: host }];
  const { publicKey, privateKey } = crypto.generateKeyPairSync("rsa", { modulusLength: 2048,
    publicKeyEncoding: { type: "spki", format: "pem" }, privateKeyEncoding: { type: "pkcs1", format: "pem" } });
  const certificate = forge.pki.createCertificate();
  certificate.publicKey = forge.pki.publicKeyFromPem(publicKey);
  certificate.serialNumber = "01" + crypto.randomBytes(15).toString("hex");
  certificate.validity.notBefore = new Date(Date.now() - 60_000);
  certificate.validity.notAfter = new Date(Date.now() + 86_400_000);
  certificate.setSubject(names);
  certificate.setIssuer(names);
  certificate.setExtensions([{ name: "subjectAltName", altNames: [{ type: 7, ip: host }] }]);
  certificate.sign(forge.pki.privateKeyFromPem(privateKey), forge.md.sha256.create());
  return { key: privateKey, cert: forge.pki.certificateToPem(certificate) };
}

module.exports = { relayCertificate };
