# Kakehashi: conversation-first Android UI

The home screen opens on Chat. Activity is a separate view of tool runs from the current session, not a new background task system. A bottom switcher leaves the conversation free of controls. Workspace and routing live in a compact top menu; the composer keeps workspace and voice one tap away. Suggested prompts fill the draft without sending anything.

The separation between conversation and progress draws from [Claude Duet’s Android screenshots](https://play.google.com/store/apps/details?id=com.anthropic.aibo): a centered header, side menus, quiet bottom navigation, and a compact composer. Scrollback supplies the true-black base. Nagisumi supplies the restrained surface outlines and quiet chrome. A bridge mark, ivory send button, and serif welcome heading give Kakehashi its own identity.

## Phone check

1. Launch on a clean install. Check Chat, Activity, Settings and the empty state. Return from Settings after enabling a provider and check that the routing label in the top-left menu updates.
2. Open the workspace picker, then tap a suggested prompt after connecting a folder. It should fill the draft without sending. Verify keyboard and gesture navigation leave Send and Stop reachable.
3. Send a benign prompt and check that the response is readable at large font size. Switch to Activity and check the existing tool status rows. Test the existing approval prompt with a disposable workspace: it should bring you to Chat and still require your decision.
4. Return to Chat. Open the top-right menu and choose Start a new chat with an existing conversation and cancel; verify the conversation is kept. Confirm New and verify that the draft and session Activity reset.
