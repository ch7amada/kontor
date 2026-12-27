# Kontor

A personal finance manager for Android that turns transaction emails from the owner's mailbox into a categorized ledger of spending and income.

## Mail

**Mailbox**:
The single email inbox Kontor reads transaction emails from.
_Avoid_: Email account, inbox (both clash with **Account**)

**Import Rule**:
A saved selector (one mailbox label or one sender address) naming which emails to import and which **Account** their transactions belong to, with a start date for backfilling history.
_Avoid_: Filter, source, connection

**Transaction Email**:
An email in the **Mailbox** matched by an **Import Rule**. One email may report several **Transactions**.
_Avoid_: Receipt, notification, bank mail

**Pull**:
One pass in which Kontor checks every **Import Rule** against the **Mailbox** and records the **Transaction Emails** it has not seen before, ready for **Extraction**.
_Avoid_: Sync, fetch, poll

**Extraction**:
Reading one **Transaction Email** to produce its **Transactions**, or to send the whole email to **Review** when any part of it cannot be read.
_Avoid_: Parsing, import

**Backfill**:
The first **Pull** of a new **Import Rule**, reaching back to its start date.

## Ledger

**Transaction**:
A single movement of money in EUR, either outgoing or incoming, belonging to one **Account**, either reported by a **Transaction Email** or entered by hand.
_Avoid_: Payment, booking, entry, expense

**Refund**:
An incoming **Transaction** returning money from an earlier purchase; it never modifies the original **Transaction**.

**Account**:
Where money came from or went to: the Giro account whose **Transactions** arrive by email, or Cash for manual entries.
_Avoid_: Wallet, card, email account

**Balance**:
The amount in an **Account** as last reported by a **Transaction Email**. The overview shows it plus the **Transactions** entered in **Review** for emails received since, which the bank's next **Balance** will include.
_Avoid_: Saldo, total

**Gap**:
A mismatch where the previous **Balance** plus a **Transaction Email**'s **Transactions** does not equal the new **Balance**, meaning **Transactions** were missed.

**Acknowledged**:
A **Gap** the owner has chosen to accept without filling it.
_Avoid_: Dismissed (reserved for **Transaction Emails** in **Review**)

**Original Amount**:
The amount and currency a **Transaction** was charged in when that was not EUR, kept for reference only.

**Merchant**:
The counterparty of a **Transaction** as named in its **Transaction Email**.
_Avoid_: Payee, vendor, shop

**Category**:
A classification of a **Transaction** chosen by the owner, used for the monthly overview. Categories form a flat list.
_Avoid_: Tag, label (clashes with mailbox labels)

**Merchant Category**:
The **Category** the owner last gave a **Merchant**, applied automatically to that **Merchant**'s existing uncategorized **Transactions** and new **Transactions**. The owner can see, change and remove every saved one.

**Category Exception**:
A **Transaction** whose **Category** (or lack of one) the owner set for it alone: it does not change the **Merchant Category**, and the **Merchant Category** is never applied to it.
_Avoid_: Override, one-off

## Review

**Review**:
The list of **Transaction Emails** Kontor could not confidently turn into a **Transaction**, awaiting the owner's decision.
_Avoid_: Inbox (clashes with **Mailbox**), queue

**Dismissed**:
A **Transaction Email** the owner decided in **Review** is not a transaction. It is never imported again.

## German UI wording

The UI is German-only. Use exactly these words for the terms above:

| Term | UI |
|---|---|
| Transaction | Umsatz |
| Account | Konto |
| Balance | Kontostand |
| Merchant | Händler |
| Category | Kategorie |
| Merchant Category | Händler-Kategorie |
| Category Exception | Ausnahme |
| Review | Prüfen |
| Gap | Lücke |
| Acknowledged | Zur Kenntnis genommen |
| Import Rule | Importregel |
| Mailbox | Postfach |
| Pull | Abruf |
| Refund | Erstattung |
