package ci

import (
	shared "github.com/pyrlyn/ci/steps"
)

workflows: "publish-central": {
	name: "Publish to Maven Central"

	// Runs when a release tag is pushed. The tag must equal v<VERSION_NAME> from gradle.properties
	// (Maven Central releases are immutable, so a pre-release tag such as v0.1.0-rc.1 must not publish 0.1.0).
	on: {
		push: tags: ["v*"]
	}
	permissions: contents: "read"
	concurrency: {
		group:                "publish-central-${{ github.ref }}"
		"cancel-in-progress": false
	}
	jobs: publish: {
		// Kotlin/Native macOS targets need a macOS host; the same host cross-compiles the Linux targets, so one job publishes every target. Public repositories get GitHub-hosted macOS runners for free. To use the self-hosted Mac instead, set runs-on to [self-hosted, xcode-27-local] (only safe while the repository does not run untrusted pull requests on it).
		"runs-on":         "macos-latest"
		"timeout-minutes": 60
		steps: [{
			uses: shared.#Actions.checkout.ref
			with: "persist-credentials": false
		}, {
			uses: shared.#Actions.setupJava.ref
			with: {
				distribution:   "temurin"
				"java-version": "21"
			}
		}, {
			name: "Check that the tag matches VERSION_NAME"
			run: """
				version="$(sed -n 's/^VERSION_NAME=//p' gradle.properties)"
				if [ "v${version}" != "${GITHUB_REF_NAME}" ]; then
				  echo "Tag ${GITHUB_REF_NAME} does not match VERSION_NAME ${version}; refusing to publish." >&2
				  exit 1
				fi

				"""
		}, {

			// Uploads a signed deployment of the :procwatch library (not the CLI) to the Central Portal. It stays there until you press Publish.
			// For fully automatic releases use publishAndReleaseToMavenCentral instead.
			name: "Build, sign and upload to Maven Central"
			env: {
				ORG_GRADLE_PROJECT_mavenCentralUsername:       "${{ secrets.SONA_USERNAME }}"
				ORG_GRADLE_PROJECT_mavenCentralPassword:       "${{ secrets.SONA_PASSWORD }}"
				ORG_GRADLE_PROJECT_signingInMemoryKey:         "${{ secrets.SONA_GPG_KEY }}"
				ORG_GRADLE_PROJECT_signingInMemoryKeyPassword: "${{ secrets.SONA_GPG_PASSPHRASE }}"
				ORG_GRADLE_PROJECT_signAllPublications:        "true"
			}
			run: "./gradlew --no-daemon :procwatch:publishToMavenCentral"
		}]
	}
}
