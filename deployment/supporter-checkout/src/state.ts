// The signed `state` carried through Stripe's success URL (design, "Payment flow"): which Gallery to send the person
// back to, bound to the payment's recovery code so it cannot be paired with another session.

export interface CheckoutState {
  returnUrl: string;
  recoveryCode: string;
  exp: number;
}

const encoder = new TextEncoder();
const toBase64Url = (bytes: Uint8Array) =>
  btoa(String.fromCodePoint(...bytes))
    .replaceAll('+', '-')
    .replaceAll('/', '_')
    .replace(/=+$/, '');
const fromBase64Url = (text: string) =>
  Uint8Array.from(atob(text.replaceAll('-', '+').replaceAll('_', '/')), (c) =>
    c.codePointAt(0)!,
  );

const hmacKey = (secret: string) =>
  crypto.subtle.importKey(
    'raw',
    encoder.encode(secret),
    { name: 'HMAC', hash: 'SHA-256' },
    false,
    ['sign', 'verify'],
  );

export const signState = async (
  state: CheckoutState,
  secret: string,
): Promise<string> => {
  const body = toBase64Url(encoder.encode(JSON.stringify(state)));
  const mac = new Uint8Array(
    await crypto.subtle.sign(
      'HMAC',
      await hmacKey(secret),
      encoder.encode(body),
    ),
  );
  return `${body}.${toBase64Url(mac)}`;
};

/** The state, or null when it was edited, malformed or expired. */
export const verifyState = async (
  text: string,
  secret: string,
  now = Date.now(),
): Promise<CheckoutState | null> => {
  const [body, mac] = text.split('.');
  if (!body || !mac) {
    return null;
  }
  try {
    const valid = await crypto.subtle.verify(
      'HMAC',
      await hmacKey(secret),
      fromBase64Url(mac) as BufferSource,
      encoder.encode(body),
    );
    if (!valid) {
      return null;
    }
    const state = JSON.parse(
      new TextDecoder().decode(fromBase64Url(body)),
    ) as CheckoutState;
    return state.exp > now ? state : null;
  } catch {
    return null;
  }
};

/** Constant-time comparison of two secrets. */
export const sameSecret = (a: string, b: string) => {
  const left = encoder.encode(a);
  const right = encoder.encode(b);
  let diff = left.length ^ right.length;
  for (let i = 0; i < Math.max(left.length, right.length); i++) {
    diff |= (left[i] ?? 0) ^ (right[i] ?? 0);
  }
  return diff === 0;
};
