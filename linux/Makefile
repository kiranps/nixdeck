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
	echo "Updated nix/release-hashes.nix for $$tag"
