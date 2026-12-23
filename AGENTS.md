# PocketDroid Agent Rules

Every AI agent working on **PocketDroid** (`com.example.pocketdroid`) must follow these rules:

1. **Read `PROJECT_LOG.md` before doing anything.**
2. **After every change, add a row to the `Change history` table in `PROJECT_LOG.md`** with today's date, what changed, which files were touched, and whether the build passed.
3. **When something fails, add a row to `Known problems and fixes` in `PROJECT_LOG.md`**, including the exact error text.
4. **Never remove old rows.** Only add new rows to `Change history` and `Known problems and fixes`.
5. **Keep the `Architecture` and `Build settings` sections accurate** whenever the architecture, dependencies, or Gradle settings change.
6. **End every task with a short report** containing:
   - Files created
   - Files changed
   - Build result
7. **Never run `connectedDebugAndroidTest` or uninstall the app.** It wipes the installed Alpine and n8n data. Verify with `assembleDebug` and unit tests only.
