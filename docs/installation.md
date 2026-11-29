# Installation

Every way to get `denote` onto your machine — install script, manual
release download, building from source — plus the optional runtime tools
and shell completions.

## Install script (macOS/Linux)

```sh
sh -c '
  set -eu
  f=$(mktemp)
  cleanup() { rm -f "$f"; }
  trap cleanup 0
  trap "exit 1" HUP INT TERM
  curl --disable --fail --silent --show-error --location --proto "=https" --proto-redir "=https" \
    --output "$f" https://raw.githubusercontent.com/unravel-team/denote-mono/main/install.sh
  sh "$f"
'
```

The script installs `~/.local/bin/denote` for Apple Silicon or Linux (arm64 or amd64). It does not install helper tools or edit shell files. Add
`~/.local/bin` to your PATH if needed. Run `denote skill setup` next.

For an exact release, pass its tag to the saved installer, for example
`sh install.sh v1.2.150`. The installer requires one SHA-256 entry in
`SHA256SUMS` for the matching `denote_VERSION_OS_ARCH.tar.gz`. It checks
the archive before extraction and runs the new binary’s version check
before replacing the old one. These checks rely on trusting the public
GitHub release. They are not a publisher signature. macOS builds are unsigned.
Linux binaries need glibc 2.39 or newer (Ubuntu 24.04 or equivalent).

## Manual release download

Download `SHA256SUMS` and your archive from the **same tag** on
[GitHub Releases](https://github.com/unravel-team/denote-mono/releases).
Choose `darwin_arm64`, `linux_arm64`, or `linux_amd64`. Intel macOS is unsupported.
For example, on Apple Silicon, hash `denote_X.Y.Z_darwin_arm64.tar.gz` with
`shasum -a 256`. On Linux, use `sha256sum`. Stop unless the checksum file
contains exactly one entry for that filename and the hashes match.
Extract `denote` from the verified archive and copy it to `~/.local/bin`.

## Update a native installation

Installed releases check for updates at most once a day during normal use. A separate process checks for a new tag. The next command can print a notice on stderr. It never installs the update. Set `DENOTE_NO_UPDATE_CHECK=1` to disable notices. The check uses `$XDG_CACHE_HOME/denote`, or `~/.cache/denote` by default.

Run `denote update --check` to print installed and latest versions without
changing files. Run `denote update` to install the latest version, or
`denote update v1.2.150` to select a tag. Only an explicit tag can downgrade.
The update replaces the running executable, even when started through a
symlink. Source and JVM runs cannot replace an installed binary.

## Build from source

The release build uses the JDK in Oracle GraalVM 21, the
[Clojure CLI](https://clojure.org/guides/install_clojure), and GNU make.
See [Release](release.md) for the tested tool versions and check tools.
A binary install does not need Java.

```sh
git clone https://github.com/unravel-team/denote-mono.git
cd denote-mono
make test
```

## Build a native binary from source

Use `java` and `native-image` from the same GraalVM JDK. Put that JDK's
`bin` directory on your `PATH`, then build and install the executable:

```sh
make native
install -m 755 projects/denote-cli/target/denote ~/.local/bin/denote
denote --version
```

`make native` finds `native-image` on your `PATH` or under
`~/.local/share/graalvm`; override with `make native NATIVE_IMAGE=...`.

## Run a locally built JAR

```sh
make build
alias denote='java -jar /path/to/denote-mono/projects/denote-cli/target/denote-cli-X.Y.N-standalone.jar'
```

## Runtime tools

Some features use external tools when available; PDF ingest requires one:

- `fzf` — **strongly recommended** (`brew install fzf`). Makes `find` and
  `grep` interactive on a terminal: fzf narrows the results, **Enter
  opens the selection in your editor, Ctrl-P prints it** for piping.
- `rg` (ripgrep) — accelerates `denote grep`.
- `fd` — accelerates the note listing behind `denote find`, `links`,
  and `backlinks`.
- `pdftotext` (Poppler) — required for PDF sources in `denote llm-wiki start`.
- `$VISUAL` / `$EDITOR` — the editor used to open notes (falls back to
  `vi`).

Install these tools separately if you need them.

## Agent skill

Denote does not need an internal agent or a model provider.
Run `denote skill show` to read its agent workflow.
Run `denote skill setup --target /path/to/skills` to install its discovery loader.
The default target is `~/.agents/skills`. Setup refuses unrelated or modified destinations.

## Shell completions

Generated from the same command tables the CLI parses with, so they
never drift:

```sh
source <(denote completions bash)                          # bash, in ~/.bashrc
denote completions zsh > ~/.zsh/completions/_denote        # zsh, on your $fpath
denote completions fish > ~/.config/fish/completions/denote.fish
```

Next: [configure](configuration.md) your notes directory with
`denote init`, or take the [quickstart](quickstart.md).
