# Java preview pilot

Use the [release criteria](product-and-release.md#success-criteria-for-a-moderated-pilot) and the [workflow inventory](java-workflow-parity.md) with five representative Oracle developers or analysts. The table below is blank. Automated test runs do not count as participant sessions.

## Before each session

1. Use an isolated TEST connection, synthetic rows, an empty workspace and the same reviewed JAR. Record its SHA256 and the Windows and Oracle versions once.
2. Copy the tracking table to a local spreadsheet. Keep names, credentials, SQL, bind values, screenshots and private data out of the record. Use only the session numbers below.
3. Give the participant a test profile and a sample workspace file with a read-only bind query. Start with a clean application profile. Keep auto-commit off.

## Tasks

1. Start timing when the participant sees the workbench. Ask them to find the profile, identify its environment, connect, open the file, enter a bind and run the query. Stop timing at the first correct result.
2. Ask what Commit and Rollback would do in this tab. Record the answer before any edit. If the environment or transaction answer is incorrect, stop the write task and record the reason.
3. On synthetic data, edit a single row, apply it, inspect it from a second tab, roll back and verify the original value. Ask the participant to explain which session owned the change.
4. Check a background query notification and taskbar progress without losing focus. Check theme and scale changes. Using approved test links, verify the browser and email handler open. Close the mail draft without sending.
5. Record completion, elapsed seconds, prompts needed and brief non-identifying confusion points. Close the application and clear the isolated test data according to the test environment procedure.

| Session | First SELECT seconds | Correct result | Environment identified | Commit and Rollback explained | Edit reversed | Visual and link checks | Help or confusion |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 1 | | | | | | | |
| 2 | | | | | | | |
| 3 | | | | | | | |
| 4 | | | | | | | |
| 5 | | | | | | | |

## Decision

At least four of five participants should connect and return the correct result within 300 seconds. All five should identify the environment and explain both transaction actions before editing. Report incomplete sessions explicitly. Repeat affected tasks after material workflow changes. The release owner must review pilot results, scope exceptions, hosted CI and rollback evidence before changing the default download.
