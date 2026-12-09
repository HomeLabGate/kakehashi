# Kakehashi: conversation-first Android UI

Chat and Activity sit in a pill-shaped bottom dock. Chat uses charcoal replies and warm dark outgoing bubbles on a true-black canvas. Open the full-height navigation drawer to switch views, choose a workspace, see provider routing, or open Prompt starters. The starters only fill the draft and leave existing text intact.

Activity shows the latest state for each tool in the current chat. Search by tool name and filter to Running or Failed. This is local UI state, not a scheduler, a new tool integration, or a background session. The design follows [Claude Duet’s Android layout](https://play.google.com/store/apps/details?id=com.anthropic.aibo), Scrollback’s black canvas, and Nagisumi’s quiet chrome.

## Phone check

1. Launch on a clean install. Open Chat, Activity, and the drawer. Verify the drawer closes via Back, its close button, and a tap outside it. Open Gateway settings and return; the drawer routing caption should reflect provider configuration.
2. Open Prompt starters and pick the outline starter. It should draft text without sending. Pick a workspace starter after granting a disposable folder; check that it appends rather than replacing any draft. Verify the mic and Send/Stop remain visible when typing.
3. With a configured provider and disposable workspace, trigger a benign tool run. Check the Running filter while the tool is running and use Search tools after it completes. With a benign failed run, check the Failed filter. An existing approval prompt should bring Chat forward and still require a decision.
4. Open the top-right menu and choose Start a new chat. Cancel and confirm the previous conversation remains; repeat and confirm the conversation and Activity filters reset.
