# Learned Merchant Categories by default, the local LLM only as an option

New Transactions start uncategorized. When the owner gives a Transaction a Category, it becomes that Merchant's Merchant Category and every later Transaction of the same Merchant (exact string) gets it automatically. The saved Merchant Categories are listed in Einstellungen, where each can be changed or removed. This is how Kontor categorizes by default.

The local LLM Category Suggester of ADR-0005 stays in the code but is off unless the owner turns it on: the `ollama` service is in the `llm` compose profile, and the server only uses it when `KONTOR_OLLAMA_URL` is set.

## Considered Options

- **The LLM on by default (ADR-0005 as built).** Rejected for now. It costs a ~4.6 GB model download and RAM on a home server shared with Immich and Nextcloud, for Vorschläge the owner still has to confirm, while the Merchants of one person's bank account repeat often enough that learning from the owner's own choices covers most Transactions.
- **Removing the LLM code.** Rejected. It is tested and isolated behind the `CategorySuggester` port, so keeping it as an option costs little.
