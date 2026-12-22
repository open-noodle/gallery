// The function's own pages. Plain HTML; everything echoed goes through escapeHtml.

export const escapeHtml = (text: string) =>
  text
    .replaceAll('&', '&amp;')
    .replaceAll('<', '&lt;')
    .replaceAll('>', '&gt;')
    .replaceAll('"', '&quot;')
    .replaceAll("'", '&#39;');

const layout = (title: string, body: string) => `<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>${escapeHtml(title)}</title>
<style>
body{font:16px/1.5 system-ui,sans-serif;max-width:34rem;margin:3rem auto;padding:0 1rem;color:#1f2328;background:#fafafa}
h1{font-size:1.6rem;margin:0 0 .5rem}code{display:block;word-break:break-all;background:#fff;border:1px solid #ddd;border-radius:.5rem;padding:.75rem;font-size:.85rem}
button,a.button{display:inline-block;margin:.75rem .5rem 0 0;padding:.6rem 1.1rem;border-radius:999px;border:0;background:#f5c400;color:#1f2328;font-weight:600;text-decoration:none;cursor:pointer}
input{display:block;width:100%;box-sizing:border-box;margin:.25rem 0 .75rem;padding:.6rem;border:1px solid #ccc;border-radius:.5rem;font-size:1rem}
.muted{color:#656d76;font-size:.9rem}
</style></head><body>${body}</body></html>`;

const codeLine = (recoveryCode: string, recoverUrl: string) =>
  `<p>Your code: <strong>${escapeHtml(recoveryCode)}</strong>. Save it: with this code and the email you paid with,
you can get your key again at <a href="${escapeHtml(recoverUrl)}">${escapeHtml(recoverUrl)}</a>. It is on your receipt too.</p>`;

export const thanksPage = (
  key: string,
  forwardUrl: string | null,
  recoverUrl: string,
  recoveryCode: string,
) => {
  const forward = forwardUrl ? escapeHtml(forwardUrl) : null;
  const recovery = `<p>This is your supporter key. If your Gallery doesn't show you as a supporter, copy it and
paste it on your Gallery's supporter page.</p>
<code id="key">${escapeHtml(key)}</code>
<button type="button" id="copy">Copy</button>${forward ? `<a class="button" href="${forward}">Back to Gallery</a>` : ''}
${codeLine(recoveryCode, recoverUrl)}`;
  const copyScript = `document.getElementById('copy').addEventListener('click', () => navigator.clipboard.writeText(document.getElementById('key').textContent));`;
  if (!forward) {
    return layout(
      'Thank you',
      `<h1>Thank you!</h1>\n<p>Your support went through.</p>\n${recovery}\n<script>${copyScript}</script>`,
    );
  }
  // When it works the payer never sees the key: the first visit forwards at once and the Gallery activates it. A
  // second visit (Back, or a Gallery that could not be reached) shows the key and the recovery code instead.
  return layout(
    'Thank you',
    `<h1>Thank you!</h1>
<p id="going">Taking you back to your Gallery…</p>
<section id="recovery" hidden>${recovery}</section>
<noscript><style>#recovery{display:block}#going{display:none}</style></noscript>
<script>
${copyScript}
const seen = 'forwarded:' + ${JSON.stringify(recoveryCode)};
if (sessionStorage.getItem(seen)) {
  document.getElementById('going').hidden = true;
  document.getElementById('recovery').hidden = false;
} else {
  sessionStorage.setItem(seen, '1');
  location.assign(${JSON.stringify(forwardUrl).replaceAll('<', '\\u003c')});
}
</script>`,
  );
};

export const pendingPage = (recoverUrl: string, recoveryCode: string) =>
  layout(
    'Payment still being confirmed',
    `<h1>Almost there</h1>
<p>Your payment is still being confirmed. Once it is, get your supporter key at the address below.</p>
${codeLine(recoveryCode, recoverUrl)}`,
  );

export const errorPage = (message: string, recoverUrl?: string) =>
  layout(
    'Something went wrong',
    `<h1>Something went wrong</h1><p>${escapeHtml(message)}</p>${
      recoverUrl
        ? `<p><a href="${escapeHtml(recoverUrl)}">Find your supporter key</a></p>`
        : ''
    }`,
  );

export const recoverPage = (notice?: { code: string; message: string }) =>
  layout(
    'Find your supporter key',
    `<h1>Find your supporter key</h1>
${notice ? `<p>${escapeHtml(notice.message)}</p>` : ''}
<form method="post" action="/recover">
<label>Code from your receipt<input name="code" required maxlength="20" value="${escapeHtml(notice?.code ?? '')}"></label>
<label>Email you paid with<input name="email" type="email" required maxlength="200"></label>
<button type="submit">Find my key</button>
</form>`,
  );
