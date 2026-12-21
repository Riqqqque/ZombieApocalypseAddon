# Release Checklist

Use this for the 26.1.2 port. Run the main branch checklist separately for the other three builds.

## Code and versions

- Confirm the intended Minecraft, loader, mapping, and API versions in the root Gradle project.
- Review the diff for gameplay conflicts, permissions, command completion, config compatibility, and server-only safety.
- Check the 3.x version and exact NeoForge 26.1.2 dependency.
- Keep old commands and config keys compatible unless a breaking change is clearly documented.

## Verification

- Run `./gradlew clean build --console=plain --warning-mode all`.
- Run the Markdown table check for the repository and wiki.
- Verify fresh startup and a copied 1.21.1 upgrade on isolated test servers. Check world state, stats, permissions, config, gameplay, restart and rollback.
- Inspect jar names, descriptors, versions, server-only metadata, and SHA-256 hashes.
- Confirm the port jar is present in `build/modrinth`.

## Documentation

- Update README versions, commands, installation notes, and current behavior.
- Update the wiki home, FAQ, setup guides, command reference, config guide, troubleshooting, and release notes when affected.
- Run the tests to regenerate `build/docs`, copy `build/docs/Config-Reference.md` to the wiki, and compare `build/docs/command-tree.txt` with the wiki Commands page.
- Update the Modrinth and CurseForge descriptions when behavior or support information changes.
- Write a short release changelog containing only features, fixes, and important compatibility notes.

## Publish and verify

- Commit and push the main repository and wiki.
- Create the GitHub tag and release with the tested port jar.
- Upload the verified file to Modrinth and CurseForge with the correct loader and game-version metadata.
- Verify remote client access with and without the mod on a matching test instance.
- Verify public version pages, filenames, hashes, release text, and CI status.
- Remove reproducible Gradle/runtime output after verification while keeping the release jars in `build/modrinth`.
