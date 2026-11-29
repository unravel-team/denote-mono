HOME := $(shell echo $$HOME)
HERE := $(shell echo $$PWD)
CLOJURE_SOURCES := $(shell find . -name '*.clj' -not -path './.clj-kondo/*' -not -path './target/*' -not -path './projects/*/target/*')

SHELL = /bin/bash -Eeu
.DEFAULT_GOAL := help

.PHONY: help
help: ## A brief explanation of everything you can do
	@awk '/^[a-zA-Z0-9_-]+:.*##/ { \
		printf "%-25s # %s\n", \
		substr($$1, 1, length($$1)-1), \
		substr($$0, index($$0,"##")+3) \
	}' $(MAKEFILE_LIST)

.PHONY: doctor
doctor: ## Verify toolchain prerequisites
	@for cmd in clojure clj-kondo zprint tagref; do \
		command -v $$cmd >/dev/null 2>&1 || { echo "$$cmd is required"; exit 1; }; \
	done
	@echo "denote-mono Clojure/Polylith scaffold ready."

.PHONY: init
init: install-kondo-configs install-zprint-config     ## Bootstrap tooling

.clj-kondo:
	mkdir .clj-kondo

.PHONY: install-kondo-configs
install-kondo-configs: .clj-kondo
	clj-kondo --lint "$$(clojure -A:dev:test:cider:build -Spath)" --copy-configs --skip-lint

.PHONY: check-zprint-config
check-zprint-config:
	@echo "Checking (HOME)/.zprint.edn..."
	@if [ ! -f "$(HOME)/.zprint.edn" ]; then \
		echo "Error: ~/.zprint.edn not found"; \
		echo "Please create ~/.zprint.edn with the content: {:search-config? true}"; \
		exit 1; \
	fi
	@if ! grep -q "search-config?" "$(HOME)/.zprint.edn"; then \
		echo "Warning: ~/.zprint.edn might not contain required {:search-config? true} setting"; \
		echo "Please ensure this setting is present for proper functionality"; \
		exit 1; \
	fi

.zprint.edn:
	@echo "Creating .zprint.edn..."
	@echo '{:fn-map {"with-context" "with-meta"}, :map {:indent 0}}' > $@

.dir-locals.el:
	@echo "Creating .dir-locals.el..."
	@echo ';;; Directory Local Variables         -*- no-byte-compile: t; -*-' > $@
	@echo ';;; For more information see (info "(emacs) Directory Variables")' >> $@
	@echo '((clojure-dart-ts-mode . ((apheleia-formatter . (zprint))))' >> $@
	@echo ' (clojure-jank-ts-mode . ((apheleia-formatter . (zprint))))' >> $@
	@echo ' (clojure-mode . ((apheleia-formatter . (zprint))))' >> $@
	@echo ' (clojure-ts-mode . ((apheleia-formatter . (zprint))))' >> $@
	@echo ' (clojurec-mode . ((apheleia-formatter . (zprint))))' >> $@
	@echo ' (clojurec-ts-mode . ((apheleia-formatter . (zprint))))' >> $@
	@echo ' (clojurescript-mode . ((apheleia-formatter . (zprint))))' >> $@
	@echo ' (clojurescript-ts-mode . ((apheleia-formatter . (zprint)))))' >> $@

.PHONY: install-zprint-config
install-zprint-config: check-zprint-config .zprint.edn .dir-locals.el
	@echo "zprint configuration files created successfully."

# The Clojure CLI aliases that will be selected for main options for `repl`.
# Feel free to upgrade this, or to override it with an env var named DEPS_MAIN_OPTS.
# Expected format: "-M:alias1:alias2"
DEPS_MAIN_OPTS ?= "-M:dev:test:logs-dev:cider"

.PHONY: repl
repl:    ## Launch a REPL using the Clojure CLI
	clojure $(DEPS_MAIN_OPTS);

.PHONY: check-tagref
check-tagref:
	tagref

.PHONY: check-cljkondo
check-cljkondo:
	clj-kondo --lint $(CLOJURE_SOURCES)

.PHONY: check-zprint
check-zprint:
	zprint --url-only "file://$(CURDIR)/.zprint.edn" -fsc $(CLOJURE_SOURCES)

# Loading the CLI entry namespace transitively compiles every brick.
# Scoped to denote_mono files: dependency warnings are outside this workspace. Reflection that the JVM tolerates kills
# the GraalVM native image at runtime, so warnings fail the build.
.PHONY: check-reflection
check-reflection:
	@output=$$(clojure -M:dev -e "(set! *warn-on-reflection* true) (require 'denote-mono.cli.core)" 2>&1) || { echo "$$output" >&2; exit 1; }; \
	if grep 'Reflection warning, denote_mono' <<< "$$output"; then exit 1; fi

.PHONY: check
check: check-tagref check-cljkondo check-zprint check-reflection ## Check lint/static analysis/formatting
	@echo "All checks passed!"

.PHONY: format
format: ## Format Clojure code with zprint
	@if [ -n "$(CLOJURE_SOURCES)" ]; then zprint --url-only "file://$(CURDIR)/.zprint.edn" -lfw $(CLOJURE_SOURCES); fi

.PHONY: test-unit
test-unit: ## Run unit tests through cognitect test-runner
	clojure -M:dev:test

.PHONY: test-poly
test-poly: ## Run Polylith tests
	clojure -M:poly test

.PHONY: test
test: test-version test-install test-make test-unit ## Run default test suite

.PHONY: test-install
test-install: ## Exercise installation against a disposable offline release
	sh scripts/install_test.sh $(if $(NATIVE_TEST_BIN),"$(NATIVE_TEST_BIN)")

.PHONY: test-version
test-version:
	bash scripts/version_test.sh

.PHONY: test-coverage
test-coverage:   # Run coverage reports for the code using Clofidence
	clojure -X:dev:test:clofidence

.PHONY: uberjar
uberjar: ## Build the denote-cli uberjar (no checks)
	clojure -T:build uberjar :project denote-cli

.PHONY: build
build: check uberjar ## Build denote-cli uberjar after full checks

# Path to GraalVM's native-image: PATH first, then a user-local install
# under ~/.local/share/graalvm (macOS bundle layout).
NATIVE_IMAGE ?= $(or $(shell command -v native-image 2>/dev/null),$(lastword $(wildcard $(HOME)/.local/share/graalvm/*/Contents/Home/bin/native-image)))

.PHONY: native-image
native-image:
	@test -n "$(NATIVE_IMAGE)" || { echo "native-image not found; install GraalVM or set NATIVE_IMAGE"; exit 1; }
	$(NATIVE_IMAGE) -march=compatibility -jar "projects/denote-cli/target/denote-cli-$$(bash scripts/version.sh build-version)-standalone.jar" \
	  -o projects/denote-cli/target/denote \
	  --features=clj_easy.graal_build_time.InitClojureClasses \
	  --initialize-at-build-time=com.fasterxml.jackson \
	  --initialize-at-build-time=org.slf4j \
	  --enable-url-protocols=http,https \
	  --no-fallback

.PHONY: native
native: build native-image ## Build a native binary with GraalVM native-image

.PHONY: release-notes
release-notes: ## Preview release notes for the commit used by make release
	@bash scripts/release-notes.sh

.PHONY: release
release: ## Build, verify and package the host archive without publishing
	@bash scripts/release.sh local

BINDIR ?= $(HOME)/.local/bin

.PHONY: install uninstall dev clean-cache test-all test-make
install: native ## Build and install the native executable in BINDIR
	@install -d "$(BINDIR)"
	@install -m 755 projects/denote-cli/target/denote "$(BINDIR)/denote"

uninstall: ## Remove the denote executable from BINDIR
	@rm -f -- "$(BINDIR)/denote"

dev: ## Run from source, e.g. make dev ARGS=version
	@clojure -M:dev -m denote-mono.cli.core $(ARGS)

clean-cache: ## Remove only the project classpath cache
	@test ! -L .cpcache
	@rm -rf -- .cpcache

test-all: test ## Run all default offline tests

test-make:
	@sh scripts/make_test.sh

.PHONY: clean
clean: ## Delete generated artifacts
	rm -rf target/ .cpcache/ projects/*/target

# VERSION holds major.minor; scripts/version.sh computes the Git HEAD count
# at build time (see build.clj). The release
# targets bump the stored pair and commit the bump as its own jj change,
# stepping off any in-progress working copy first.
VERSION_FILE := VERSION

define commit_version_bump
	if [ -n "$$(jj diff --summary)" ] || [ -n "$$(jj log -r @ --no-graph -T description)" ]; then jj new; fi; \
	printf '%s.%s\n' "$(1)" "$(2)" > $(VERSION_FILE); \
	jj desc -m "chore(release): bump version to $(1).$(2)"; \
	jj new; \
	echo "Version is now $(1).$(2)"
endef

.PHONY: minor
minor: ## Bump the minor version and commit the bump
	@IFS=. read -r major minor < $(VERSION_FILE); \
	$(call commit_version_bump,$$major,$$((minor + 1)))

.PHONY: major
major: ## Bump the major version (minor resets to 0) and commit the bump
	@IFS=. read -r major minor < $(VERSION_FILE); \
	$(call commit_version_bump,$$((major + 1)),0)

.PHONY: version
version: ## Print the HEAD version, or major.minor.0-unknown without history
	@bash scripts/version.sh version

.PHONY: install-antq
install-antq:
	@if [ -f .antqtool.lastupdated ] && find .antqtool.lastupdated -mtime +15 -print | grep -q .; then \
		echo "Updating antq tool to the latest version..."; \
		clojure -Ttools install-latest :lib com.github.liquidz/antq :as antq; \
		touch .antqtool.lastupdated; \
	else \
		echo "Skipping antq tool update..."; \
	fi

.antqtool.lastupdated:
	touch .antqtool.lastupdated

.PHONY: upgrade-deps
upgrade-deps: .antqtool.lastupdated install-antq    ## Upgrade all dependencies to their latest versions
	clojure -Tantq outdated :check-clojure-tools true :upgrade true
