.PHONY: update-release-hashes

update-release-hashes:
	@set -eu; \
	tag="$$(git describe --tags --exact-match HEAD 2>/dev/null)" || { \
		echo "error: HEAD must have an exact Git tag" >&2; exit 1; \
	}; \
	case "$$tag" in \
		v*) version="$${tag#v}" ;; \
		*) echo "error: current Git tag must start with v" >&2; exit 1 ;; \
	esac; \
	cargo_version="$$(sed -n 's/^version = "\([^"]*\)"$$/\1/p' Cargo.toml | head -n 1)"; \
	if [ "$$version" != "$$cargo_version" ]; then \
		echo "error: tag $$tag does not match Cargo.toml version $$cargo_version" >&2; exit 1; \
	fi; \
	branch="$$(git symbolic-ref --quiet --short HEAD)" || { \
		echo "error: switch to a branch at $$tag before updating release hashes" >&2; exit 1; \
	}; \
	git rev-parse --verify '@{upstream}' >/dev/null 2>&1 || { \
		echo "error: branch $$branch must have a configured upstream before updating release hashes" >&2; exit 1; \
	}; \
	remote="$$(git config --get "branch.$$branch.remote")"; \
	upstream_ref="$$(git config --get "branch.$$branch.merge")"; \
	get_hash() { \
		target="$$1"; \
		archive="nixdeck-$${tag}-$${target}.tar.gz"; \
		checksum_url="https://github.com/kiranps/nixdeck/releases/download/$${tag}/$${archive}.sha256"; \
		digest="$$(curl --fail --silent --show-error --location "$$checksum_url" | awk 'NR == 1 { print $$1 }')"; \
		case "$$digest" in \
			????????????????????????????????????????????????????????????????) ;; \
			*) echo "error: invalid SHA-256 checksum for $$archive" >&2; return 1 ;; \
		esac; \
		printf '%s' "$$digest" | grep -Eq '^[[:xdigit:]]{64}$$' || { echo "error: invalid SHA-256 checksum for $$archive" >&2; return 1; }; \
		nix hash convert --hash-algo sha256 --to sri "$$digest"; \
	}; \
	x86_64_hash="$$(get_hash x86_64-unknown-linux-musl)"; \
	aarch64_hash="$$(get_hash aarch64-unknown-linux-musl)"; \
	tmp_file="$$(mktemp nix/release-hashes.nix.XXXXXX)"; \
	trap 'rm -f "$$tmp_file"' 0; \
	trap 'exit 1' HUP INT TERM; \
	{ \
		printf '{ lib }:\n{\n'; \
		printf '  # Hashes for release %s.\n' "$$tag"; \
		printf '  "x86_64-linux" = "%s";\n' "$$x86_64_hash"; \
		printf '  "aarch64-linux" = "%s";\n' "$$aarch64_hash"; \
		printf '}\n'; \
	} > "$$tmp_file"; \
	mv "$$tmp_file" nix/release-hashes.nix; \
	if git diff --quiet HEAD -- nix/release-hashes.nix; then \
		echo "Release hashes for $$tag are already current; nothing to commit or push"; \
		exit 0; \
	fi; \
	git commit --only --message "build(nix): update release hashes for $$tag" -- nix/release-hashes.nix; \
	if ! git push "$$remote" "HEAD:$$upstream_ref"; then \
		echo "error: hashes committed locally but push failed; retry: git push '$$remote' 'HEAD:$$upstream_ref'" >&2; \
		exit 1; \
	fi; \
	echo "Updated, committed, and pushed nix/release-hashes.nix for $$tag"
