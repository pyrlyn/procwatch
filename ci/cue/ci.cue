package ci

import (
	"github.com/pyrlyn/ci/pipeline"
	shared "github.com/pyrlyn/ci/steps"
)

// The native test task runs the common tests and the live tests against the real operating system,
// so each system needs its own host.
_hostTests: {
	#tasks: string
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
		name: "Host tests"
		run:  "./gradlew --no-daemon \(#tasks)"
	}]
}

// Order: the tests on Linux, then on macOS. There is no linter. A failed job stops the rest.
// A pull request starts CI once, when it is opened or marked ready for review; drafts and later
// pushes start nothing. Comment `/ci` or `run ci` on the pull request to run it for the last commit
// (ci-command.yml). GitHub does not count such a run on the pull request, so `manual-result` copies
// its result to the commit.
workflows: ci: {
	name: "CI"
	on: {
		push: branches: ["main"]
		pull_request: {
			branches: ["main"]
			types:    pipeline.#PullRequestTypes
		}
		workflow_dispatch: null
	}
	permissions: contents: "read"

	// A pull request and the manual runs on its branch share a group, so a new run replaces the old one.
	concurrency: pipeline.#Concurrency & {#push: "ref", "cancel-in-progress": "${{ github.event_name != 'push' }}"}
	jobs: {
		workflows: pipeline.#Generated
		linux: {
			needs:             "workflows"
			"runs-on":         "ubuntu-latest"
			"timeout-minutes": 30
			// The demo is the only user of the public API in this repository, so compile it too.
			_hostTests & {#tasks: ":procwatch:linuxX64Test :procwatch:cli:compileKotlinLinuxX64"}
		}
		macos: {
			needs:             "linux"
			"runs-on":         "macos-latest"
			"timeout-minutes": 45
			_hostTests & {#tasks: ":procwatch:macosArm64Test"}
		}
		"manual-result": pipeline.#ManualResult & {needs: ["workflows", "linux", "macos"]}
	}
}
