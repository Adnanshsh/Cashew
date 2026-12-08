# Cashew expense webhook

Open the private Apps Script project's settings to get `WEBHOOK_TOKEN`. In Cashew, open **Account & Backup → Gemini expense logging** and enter that token once. The app already has the deployment URL. You can edit the URL when moving to a different deployment.

Enter one completed expense in Arabic or English. The keyboard microphone can dictate the text. **Log expense** saves it to the private Google Sheet and tries to record it in Cashew. **Sync now** imports expenses submitted by other clients. Cashew uses the currently selected account if its currency matches. If only one account has the expense currency, Cashew uses that account. Other items wait in the sheet until you choose or add a suitable account.

The script uses `GEMINI_API_KEY` from Script Properties and supports a `GEMINI_MODEL` override. The default is `gemini-2.5-flash`. The live project uses `gemini-3.5-flash-lite` because Gemini 2.5 Flash is unavailable to that project.

## External clients

Send a JSON POST with `text` and `token`. Include a stable `requestId` per expense to make retries safe. Apps Script returns `{ "ok": true, "expense": { "id", "timestamp", "amount", "currency", "category", "note" } }` on success. Follow the Apps Script response redirect with a GET. Submit the token in the POST body only.

For GET, include `cursor` (initially `0`), `time` (Unix milliseconds), and `sig` (the lowercase hex HMAC-SHA256 of `GET\n<time>\n<cursor>` using `WEBHOOK_TOKEN`). GET returns `expenses` and `nextCursor`. Repeat with a new signature until the cursor is null. The clock must be within two minutes of the server.

The Apps Script Web App has public reachability so mobile clients can connect. The script checks the token or short-lived signature before reading or writing expenses. The Gemini key belongs in Script Properties. Setting up this webhook alone does not give the Gemini chat app an action that calls it.

## Restore the script

Add both `Code.gs` and `appsscript.json` to Apps Script. Run `initializeWebhook` once while signed in as the owner. It creates the private ledger through the Sheets API. The manifest grants access only to Drive files used by this script and to external requests. Set the model and Gemini key in Script Properties, then deploy as a Web App that executes as the owner and is accessible to Anyone.
