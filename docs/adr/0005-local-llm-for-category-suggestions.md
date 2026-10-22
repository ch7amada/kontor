# Deterministic extraction, local LLM only for category suggestions

_Amended by ADR-0006: the local model is now opt-in; by default Categories come only from Merchant Categories._

The Sparkasse Kontowecker email is a fixed template (`<Merchant>: <amount> EUR` lines plus `Neuer Saldo`). Kontor therefore reads Transactions with plain code, and an email in an unrecognized format goes to Review. A local model (`gemma-4-E2B-it` in Ollama) is used only to propose a Category for Merchants that have none yet. Its output is limited by schema to the owner's Category names or "unknown". No email content leaves the owner's network.

## Considered Options

- **LLM extraction of the whole email.** Rejected. On the home server (i3-4000M, no GPU) it takes tens of seconds per email and can misread amounts. Code handles the fixed template exactly and instantly.
- **A hosted LLM API.** Rejected because bank data would go to a third party.
- **gemma-4-E4B-it.** It needs about 5–6.6 GB of RAM at 4-bit. The server's 7.6 GB is shared with Immich and Nextcloud, so the smaller E2B was chosen over upgrading the RAM. Ollama unloads the model shortly after use.
