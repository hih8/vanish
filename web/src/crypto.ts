export type Bytes = Uint8Array<ArrayBuffer>;

const NONCE_BYTES = 12;
const KEY_BYTES = 32;
const DEFAULT_ITERATIONS = 600_000;
const MAX_ITERATIONS = 10_000_000;
export const MIN_PASSWORD_LENGTH = 4;

const encoder = new TextEncoder();

export function toBytes(text: string): Bytes {
  return encoder.encode(text) as Bytes;
}

export function toText(bytes: Uint8Array): string {
  return new TextDecoder().decode(bytes);
}

export function concat(...parts: Uint8Array[]): Bytes {
  const all = new Uint8Array(parts.reduce((sum, part) => sum + part.length, 0));
  let offset = 0;
  for (const part of parts) {
    all.set(part, offset);
    offset += part.length;
  }
  return all;
}

export function equalBytes(a: Uint8Array, b: Uint8Array): boolean {
  return a.length === b.length && a.every((value, i) => value === b[i]);
}

/** Eight bytes, highest first, like ByteBuffer.putLong in the Android app. */
export function longBytes(value: number): Bytes {
  const bytes = new Uint8Array(8);
  new DataView(bytes.buffer).setBigInt64(0, BigInt(value));
  return bytes;
}

export function randomBytes(size: number): Bytes {
  return crypto.getRandomValues(new Uint8Array(size));
}

export async function sha256(bytes: Bytes): Promise<string> {
  return hex(await crypto.subtle.digest("SHA-256", bytes));
}

export async function hmacSha256(key: string, bytes: Bytes): Promise<string> {
  const algorithm = { name: "HMAC", hash: "SHA-256" };
  const imported = await crypto.subtle.importKey("raw", toBytes(key), algorithm, false, ["sign"]);
  return hex(await crypto.subtle.sign("HMAC", imported, bytes));
}

function hex(buffer: ArrayBuffer): string {
  return [...new Uint8Array(buffer)].map((byte) => byte.toString(16).padStart(2, "0")).join("");
}

export async function importKey(raw: Bytes): Promise<CryptoKey> {
  return crypto.subtle.importKey("raw", raw, "AES-GCM", false, ["encrypt", "decrypt"]);
}

/** AES-256-GCM. The random nonce is stored in front of the ciphertext. */
export async function encrypt(key: CryptoKey, plain: Bytes, context: Bytes): Promise<Bytes> {
  const nonce = randomBytes(NONCE_BYTES);
  const params = { name: "AES-GCM", iv: nonce, additionalData: context };
  return concat(nonce, new Uint8Array(await crypto.subtle.encrypt(params, key, plain)));
}

/** Returns null if the key is wrong or the data was damaged or tampered with. */
export async function decrypt(key: CryptoKey, data: Bytes, context: Bytes): Promise<Bytes | null> {
  if (data.length < NONCE_BYTES) {
    return null;
  }
  const params = { name: "AES-GCM", iv: data.slice(0, NONCE_BYTES), additionalData: context };
  try {
    return new Uint8Array(await crypto.subtle.decrypt(params, key, data.slice(NONCE_BYTES)));
  } catch {
    return null;
  }
}

async function derive(password: string, salt: Bytes, iterations: number): Promise<CryptoKey> {
  // Keyboards may encode the same accented letter differently.
  const secret = toBytes(password.normalize("NFC"));
  const base = await crypto.subtle.importKey("raw", secret, "PBKDF2", false, ["deriveKey"]);
  const params = { name: "PBKDF2", hash: "SHA-256", salt, iterations };
  return crypto.subtle.deriveKey(params, base, { name: "AES-GCM", length: 256 }, false, ["encrypt", "decrypt"]);
}

/**
 * Turns a password into a folder's key. The lock is JSON text in the same format as in the
 * Android app. The folder key itself is random and stored only encrypted in there.
 * Returns null for a wrong password.
 */
export async function openLock(lock: string, id: number, password: string): Promise<CryptoKey | null> {
  const values = JSON.parse(lock) as { salt: string; iterations: number; key: string };
  // A lock from a homemade file could otherwise keep the browser busy for hours.
  if (!Number.isInteger(values.iterations) || values.iterations < 1 || values.iterations > MAX_ITERATIONS) {
    throw new Error("Bad lock");
  }
  const passwordKey = await derive(password, fromBase64(values.salt), values.iterations);
  const raw = await decrypt(passwordKey, fromBase64(values.key), longBytes(id));
  return raw === null ? null : importKey(raw);
}

export async function createLock(
  id: number,
  password: string,
  iterations = DEFAULT_ITERATIONS,
): Promise<{ lock: string; key: CryptoKey }> {
  const salt = randomBytes(16);
  const raw = randomBytes(KEY_BYTES);
  const wrapped = await encrypt(await derive(password, salt, iterations), raw, longBytes(id));
  const lock = JSON.stringify({ salt: toBase64(salt), iterations, key: toBase64(wrapped) });
  const key = await importKey(raw);
  raw.fill(0);
  return { lock, key };
}

function toBase64(bytes: Bytes): string {
  return btoa(String.fromCharCode(...bytes));
}

function fromBase64(text: string): Bytes {
  return Uint8Array.from(atob(text), (char) => char.charCodeAt(0));
}
