# Deduplicate by Message-ID, not by moving emails

The server records the Message-ID of every email it has processed and never processes one twice; that record is the sole deduplication mechanism. It additionally adds a `Kontor/Imported` label for visibility but removes no labels. Moving imported emails out of the matched label was rejected as the dedup mechanism because a manual move-back, or a sender-based **Import Rule** matching the email elsewhere, would re-import it.
