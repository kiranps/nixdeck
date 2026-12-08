{ lib }:
{
  # Replace these placeholders with the archive SRI hashes before installing a release.
  "x86_64-linux" = lib.fakeHash;
  "aarch64-linux" = lib.fakeHash;
}
