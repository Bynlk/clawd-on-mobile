"use strict";

const path = require("node:path");
const { X509Certificate } = require("node:crypto");
const { createSecureContext } = require("node:tls");
const { validHost, validPort } = require("./client");
const { readRegular } = require("./files");

const hexadecimal = (value, length) => typeof value === "string" && value.length === length && /^[0-9a-f]+$/.test(value);

function validDesktopRelay({ hostname, port, fingerprint, route, secret, ca } = {}) {
  return validHost(hostname) && validPort(port) && hexadecimal(fingerprint, 64) && hexadecimal(route, 32)
    && hexadecimal(secret, 64) && (ca === undefined || (typeof ca === "string" && ca.length <= 131072));
}

function readDesktopRelay(file) {
  const config = JSON.parse(new TextDecoder("utf-8", { fatal: true }).decode(readRegular(file, 4096)));
  const { version, host, port, fingerprint, route, offerSecret, caFile } = config ?? {};
  if (version !== 1 || Object.keys(config).length !== (caFile === undefined ? 6 : 7) ||
    (caFile !== undefined && (typeof caFile !== "string" || !caFile || caFile !== caFile.trim()))) {
    throw new Error("Invalid relay file");
  }
  const ca = caFile === undefined ? undefined :
    readRegular(path.resolve(path.dirname(file), caFile), 131072).toString("utf8");
  const endpoint = { hostname: host, port, fingerprint, route, secret: offerSecret, ca };
  if (!validDesktopRelay(endpoint)) throw new Error("Invalid relay endpoint");
  if (ca !== undefined) {
    new X509Certificate(ca);
    createSecureContext({ ca, minVersion: "TLSv1.2" });
  }
  return endpoint;
}

function validPhoneRelay(profile) {
  return profile?.version === 1 && Object.keys(profile).length === 7 &&
    validHost(profile.host) && validPort(profile.port) && hexadecimal(profile.route, 32) &&
    [profile.desktopPin, profile.fingerprint, profile.dialSecret].every(value => hexadecimal(value, 64));
}

function readPhoneRelay(file) {
  const profile = JSON.parse(new TextDecoder("utf-8", { fatal: true }).decode(readRegular(file, 4096)));
  if (!validPhoneRelay(profile)) throw Error("Invalid phone profile");
  return profile;
}

module.exports = { readDesktopRelay, validDesktopRelay, readPhoneRelay, validPhoneRelay };
