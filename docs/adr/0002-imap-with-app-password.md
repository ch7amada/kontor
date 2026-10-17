# Gmail via IMAP with an app password, not the Gmail API

The server reads the Gmail **Mailbox** over IMAP using an app password (Gmail labels appear as IMAP folders). The Gmail API was rejected because a personal Google Cloud project in "testing" mode expires refresh tokens every 7 days, and publishing it means an unverified-app flow with restricted-scope paperwork. IMAP also keeps the door open to non-Gmail providers.
