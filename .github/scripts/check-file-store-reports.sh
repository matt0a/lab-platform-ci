#!/usr/bin/env bash
# Evidence that the file store's Linux-only tests really ran (main-application plan, Amendment 19, change (m);
# review finding 4). Maven passes when JUnit assumptions skip tests, so a green run alone proves nothing about the
# symbolic-link, concurrency and folder-forcing tests. The unit's gate downloads the GitHub run's backend-test-reports
# artifact and runs this script on it; a non-zero exit fails the unit's gate. Not run by CI itself.
#
# Usage: check-file-store-reports.sh <artifact folder or .zip> [run id] [commit]
#   id=<run id>; sha=$(gh run view "$id" --json headSha -q .headSha)
#   gh run download "$id" -n backend-test-reports -D .reviews/tmp/run-"$id"
#   bash .github/scripts/check-file-store-reports.sh .reviews/tmp/run-"$id" "$id" "$sha"
#
# For each of FilesystemObjectStoreTest, FilesConfigurationTest, ObjectFileFormatTest and FilesystemDurabilityTest it
# requires: the Surefire report present; at least one test; errors, failures and skipped all 0 on the testsuite; no
# <skipped> element anywhere; the run's os.name property Linux; and the named cases below present. Plain bash, grep
# and unzip only. The last two classes were added in review round 2: the stored format's fixture and the folder
# chain's order then run on Linux too.
set -u

if [[ $# -lt 1 || -z "$1" ]]; then
  echo "usage: check-file-store-reports.sh <artifact folder or .zip> [run id] [commit]" >&2
  exit 2
fi
source_path="$1"
run_id="${2:-not given}"
commit="${3:-not given}"

work="$source_path"
if [[ -f "$source_path" && "$source_path" == *.zip ]]; then
  work="$(mktemp -d)"
  if ! unzip -q "$source_path" -d "$work"; then
    echo "FAIL: cannot unzip the artifact"
    exit 1
  fi
fi
reports="$work/surefire-reports"
if [[ ! -d "$reports" ]]; then
  echo "FAIL: no surefire-reports folder in the artifact"
  exit 1
fi

problems=0
fail() {
  echo "FAIL: $*"
  problems=$((problems + 1))
}

# The value of one numeric attribute of a testsuite start tag, or nothing.
attribute() {
  printf '%s' "$1" | grep -o " $2=\"[0-9]*\"" | grep -o '[0-9][0-9]*'
}

# check <class> <required test case>...
check() {
  local class="$1"
  shift
  local file="$reports/TEST-gy.gov.moh.nphrl.labplatform.files.internal.$class.xml"
  if [[ ! -f "$file" ]]; then
    fail "$class: report missing"
    return
  fi
  local suite
  suite="$(grep -o -m1 '<testsuite [^>]*>' "$file")"
  if [[ -z "$suite" ]]; then
    fail "$class: no testsuite element"
    return
  fi
  local tests
  tests="$(attribute "$suite" tests)"
  if [[ -z "$tests" || "$tests" == "0" ]]; then
    fail "$class: no tests"
  fi
  local name value
  for name in errors failures skipped; do
    value="$(attribute "$suite" "$name")"
    if [[ "$value" != "0" ]]; then
      fail "$class: $name=${value:-absent}"
    fi
  done
  if grep -q '<skipped' "$file"; then
    fail "$class: a skipped test case"
  fi
  # The report must come from Linux, where both hosting targets run: a Windows report cannot hold this evidence.
  if ! grep -q '<property name="os.name" value="Linux"/>' "$file"; then
    fail "$class: not a report of a run on Linux"
  fi
  for name in "$@"; do
    if ! grep -q "<testcase name=\"$name\"" "$file"; then
      fail "$class: test case $name missing"
    fi
  done
  echo "$class: ${tests:-0} tests"
}

check FilesystemObjectStoreTest \
  readsDuringConcurrentOverwritesAlwaysReturnOneWholeVersion \
  aLinkInsideObjectsToAFileOutsideTheRootIsRefusedForEveryOperation \
  aSymbolicLinkFolderOnTheWayIsRefusedForEveryOperation \
  aRootThatIsASymbolicLinkStopsTheStartWithAClearMessage \
  anObjectsFolderThatIsASymbolicLinkStopsTheStart \
  aLeftoverLinkInStagingIsJudgedByItsOwnTimeAndNeverFollowed \
  foldersAreForcedOnLinuxAndNotWhereTheJdkCannotOpenAFolder
check FilesConfigurationTest \
  aRootThatIsASymbolicLinkStopsTheStartWithAClearMessage
check ObjectFileFormatTest \
  theReaderReadsTheIndependentFixture \
  theWriterProducesExactlyTheFixturesBytes \
  theStoreWritesExactlyTheFixtureAndReadsAFileHoldingIt
check FilesystemDurabilityTest \
  everyPutForcesItsWholeChainOutermostFirstThenMovesThenForcesTheFilesFolder \
  aNestedFolderRemovedFromOutsideIsRecreatedWithItsWholeChainForced \
  anObjectsFolderReplacedFromOutsideIsForcedFromTheRootAgain

if [[ "$problems" -gt 0 ]]; then
  echo "FILE STORE EVIDENCE MISSING: $problems problem(s); run $run_id, commit $commit"
  exit 1
fi
echo "FILE STORE EVIDENCE PRESENT: run $run_id, commit $commit"
