# Supplemental license provenance

`sources.json` records license texts and separately licensed assets that the bundled
package does not include in its own notices. The build verifies each stored license
hash and each bundled asset hash and rejects unused or mismatched records.

A source URL ending in `.tgz#package/...` identifies a member of an npm package
archive. The URL before `#` downloads the archive; the fragment identifies the file
inside it. The record's SHA-256 covers the extracted file, not the archive bytes.

## Monaco 0.57.0 Codicons font

Monaco's published `package.json` records VSCode commit
`6a598d4a13031703d483d103c1d934a36ad27971`. The
[lockfile at that commit](https://github.com/microsoft/vscode/blob/6a598d4a13031703d483d103c1d934a36ad27971/package-lock.json)
pins `@vscode/codicons@0.0.46-40`. Its official npm archive has integrity:

```text
sha512-sFaz0+i9FLHyqDY3/mjyYF4U8dyxcAWEqfZFF/4IQEZM/jjlbhRDOtDbHPe8P6nQktm6+QsuvlDhtOi4nSFSSQ==
```

The archive's `package/dist/codicon.ttf` is byte-for-byte identical to Monaco's
`esm/vs/base/browser/ui/codicons/codicon/codicon.ttf`. The matching SHA-256 is
`77f902557231f95c4c71ae517d09a1a842753656f5f665086b3e5ad8095538da`.
The CC BY 4.0 license text is copied unchanged from `package/LICENSE`; its
SHA-256 is `af5e030844efddbc7ab00dcfea8b019703753d4d9f5172d727c533a492aec665`.

The notices retain the Microsoft Corporation and contributors attribution and the
CC BY 4.0 link. A Monaco or Codicons upgrade must reverify the archive integrity,
extracted license, and actual bundled font before updating these records.
