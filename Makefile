# Build and push the app to a connected phone (USB or `adb connect`).
#
#   make            build the sideload debug APK, install it and open the app
#   make install    build + install only
#   make test       all JVM tests
#   make reader     build, install and open Pawn Reader on an e-reader
#   make logs       follow the app's logcat
#
# Options: FLAVOR=play  BUILD=release  SERIAL=<adb serial> (when several devices are attached)

FLAVOR ?= sideload
BUILD  ?= debug
PKG    := com.pawnai.assistant

ADB    ?= $(shell command -v adb 2>/dev/null || echo /opt/android-sdk/platform-tools/adb)
ADBS   := $(ADB) $(if $(SERIAL),-s $(SERIAL))
GRADLE := ./gradlew

# sideload + debug -> SideloadDebug
cap     = $(shell echo $(1) | sed 's/./\U&/')
VARIANT := $(call cap,$(FLAVOR))$(call cap,$(BUILD))
APK     := app/build/outputs/apk/$(FLAVOR)/$(BUILD)/app-$(FLAVOR)-$(BUILD).apk

READER_APK := reader/build/outputs/apk/debug/reader-debug.apk

.PHONY: all push apk install run device test logs uninstall clean reader reader-test

all: push

## Build, install and launch.
push: install run

apk:
	$(GRADLE) :app:assemble$(VARIANT)

install: device apk
	$(ADBS) install -r -d $(APK)
	-$(ADBS) shell pm grant $(PKG) android.permission.RECORD_AUDIO

run: device
	$(ADBS) shell am start -n $(PKG)/.MainActivity

device:
	@$(ADBS) get-state >/dev/null 2>&1 || { echo "No phone found: plug it in (USB debugging on) or adb connect <ip>"; $(ADB) devices; exit 1; }

test:
	$(GRADLE) test

## Pawn Reader (docs/READER.md): build, install and open it on the attached e-reader.
reader: device
	$(GRADLE) :reader:assembleDebug
	$(ADBS) install -r $(READER_APK)
	$(ADBS) shell am start -n com.pawnai.reader/.MainActivity

reader-test:
	$(GRADLE) :reader-core:test :reader:testDebugUnitTest

logs: device
	$(ADBS) logcat --pid=$$($(ADBS) shell pidof -s $(PKG))

uninstall: device
	$(ADBS) uninstall $(PKG)

clean:
	$(GRADLE) clean
