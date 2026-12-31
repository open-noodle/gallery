# Brazilian Portuguese

**Status:** implemented · **Scope:** strings (`i18n/gallery/pt_BR.json`) · **Discussion:** #1705

## Problem

Of Gallery's own 2,584 texts, 24 were in Brazilian Portuguese. In the apps the rest shows in English. On the web it shows in Portugal's Portuguese, which is
complete since #1738, because the browser's language library falls back from `pt-BR` to `pt`. That is no stand-in: everyday words and the way of addressing
people differ ("tela" and "ecrã", "baixar" and "transferir", "excluir" and "eliminar"), and Immich's Brazilian texts stand right beside them.

## Change

Every text of the overlay is in Brazilian Portuguese. Twenty earlier ones stay as they were. The four location notices are rewritten: they were older than the
English and did not say that data is collected while the app is closed.

- **Written from the English.** Portugal's texts showed what is meant where the English is short.
- **Words** are those Brazilian users know from Immich's `pt_BR.json` ("Lixeira", "Linha do tempo", "Pasta com senha", "Marcadores"). The iPhone's own names
  are from Apple's Brazilian pages ("Apagados", "Modo Pouca Energia", "Ajustes").
- **"Você"**, friendly and plain, with imperatives in hints and infinitives on buttons.
- A space is an "espaço", so storage is always "armazenamento".
- "Excluir" is only for deleting. Taking a photo out of an album or space is "remover", and leaving an album out of the backup is "ignorar".
- In Brazilian Portuguese the plural branch `one` is also for 0. Where the English has no number in that branch, the text has one if it would claim something
  false for 0. A few texts count with a plural where the English has a plain number, so that they never say "1 fotos".

It becomes a language the fork keeps complete, the eleventh, as the maintainer asked: `AGENTS.md` lists it, and the tests that look for missing texts
cover it. The web's list of these languages (`fork-locales.ts`) had missed Portugal's Portuguese, so both are added there.

## How it was made

AI agents wrote it from one guide and vocabulary, and five others, which had not written any of it, read every text against the English. One of the five looked only at the
meaning of texts about deleting, backup, privacy and permissions. **No native speaker has read it.**

## Tests

- `brazilian-portuguese.spec.ts` compares the values and tags of every text with the English and renders a few with 0, 1 and 5.
- Android's `StringsTest` renders a text of the overlay. It also parses every text of every language.
