# Ble TV Remote — the gates, in one command.
#
#   make check    tests, static analysis, manifest/asset/secret checks, then a build
#
# Every target stops the run at its first failure, and `make check` exits non-zero. That exit code is
# what the pull-request checklist and CI both key off; nothing here is best-effort.
#
# Device targets read a Kiosk Satellite over its remote admin API (host from the command line: they
# are read-only by default, because people are in the room). `device-audible` is the only one that
# makes a sound and it asks for an explicit flag.

PYTHON ?= python3
ANDROID_PLATFORM ?= 35
ANDROID_HOME ?= $(HOME)/Android/Sdk
export ANDROID_HOME
export ANDROID_PLATFORM

.PHONY: check test lint verify build device-preflight device-readings device-safe device-audible clean-deps

check: test lint verify build
	@echo "make check: all gates passed"

test:
	$(PYTHON) tools/test.py

lint:
	$(PYTHON) tools/lint.py

verify:
	$(PYTHON) tools/check.py

# VERSION is for a tagged build: `make build VERSION=0.3.20`. CI checks that the tag and the
# manifest agree, so this only ever restates the manifest's number.
build:
	$(PYTHON) tools/build.py --android-platform $(ANDROID_PLATFORM) $(if $(VERSION),--version $(VERSION))

device-preflight:
	$(PYTHON) tools/verify_device.py preflight

device-readings:
	$(PYTHON) tools/verify_device.py readings

device-safe:
	$(PYTHON) tools/verify_device.py safe

# Opt-in, one run at a time, only when the room agrees. CONFIRM is deliberately a human step:
#   make device-audible CONFIRM=yes
device-audible:
	@test -n "$(CONFIRM)" || { \
		echo "device-audible makes the Show click and thud. Ask the people in the room, then"; \
		echo "re-run with: make device-audible CONFIRM=yes"; \
		exit 2; }
	$(PYTHON) tools/verify_device.py audible --confirm-audible

# Drop the pinned test/build dependency so the next run fetches and re-verifies it.
clean-deps:
	rm -rf tools/.deps
