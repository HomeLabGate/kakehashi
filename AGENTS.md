# Repository instructions

Rules for AI agents and contributors working on Kakehashi.

- Work on a branch and open a draft pull request to `main`. Never push to `main`, never
  force-push, and never merge: the owner reviews and merges.
- Keep pull requests small and on one topic.
- Never commit API keys, tokens, local SDK paths, signing keys, build outputs or agent logs.
- No personal domains, IP addresses or account names in code or docs. Use generic examples
  such as `https://api.example.com` or `192.0.2.10`.
- Keep the app free of third-party runtime dependencies unless the owner agrees.
- The build uses the same Gradle, Android Gradle Plugin and SDK versions as Nagisumi's `main`
  (see `gradle/libs.versions.toml` and `gradle/wrapper/gradle-wrapper.properties`). Change them
  only together with Nagisumi.
- Say how a change was checked: built and run on a phone, unit tests only, or not tested.
