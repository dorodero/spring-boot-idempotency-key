#!/bin/sh
# ----------------------------------------------------------------------------
# Licensed to the Apache Software Foundation (ASF) under one
# or more contributor license agreements.  See the NOTICE file
# distributed with this work for additional information
# regarding copyright ownership.  The ASF licenses this file
# to you under the Apache License, Version 2.0 (the
# "License"); you may not use this file except in compliance
# with the License.  You may obtain a copy of the License at
#
#    http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing,
# software distributed under the License is distributed on an
# "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
# KIND, either express or implied.  See the License for the
# specific language governing permissions and limitations
# under the License.
# ----------------------------------------------------------------------------

# ----------------------------------------------------------------------------
# Apache Maven Wrapper startup batch script, version 3.3.2
# ----------------------------------------------------------------------------

set -e

# Find the project base dir
findBaseDir () {
  EXEC_DIR="$PWD"
  WDIR="$EXEC_DIR"
  while true; do
    if [ -d "$WDIR/.mvn" ]; then
      BASE_DIR="$WDIR"
      break
    fi
    NEW_WDIR=$(dirname "$WDIR")
    if [ "$NEW_WDIR" = "$WDIR" ]; then
      BASE_DIR="$EXEC_DIR"
      break
    fi
    WDIR="$NEW_WDIR"
  done
}
findBaseDir

WRAPPER_PROPERTIES="$BASE_DIR/.mvn/wrapper/maven-wrapper.properties"
WRAPPER_JAR="$BASE_DIR/.mvn/wrapper/maven-wrapper.jar"

if [ -f "$WRAPPER_PROPERTIES" ]; then
  DISTRIBUTION_URL=$(grep distributionUrl "$WRAPPER_PROPERTIES" | cut -d= -f2- | tr -d '\r')
fi

# Determine the Maven home directory
MAVEN_USER_HOME="${MAVEN_USER_HOME:-$HOME/.m2}"
WRAPPER_DIR="$MAVEN_USER_HOME/wrapper"
DISTRIBUTION_NAME=$(basename "$DISTRIBUTION_URL" -bin.zip)
MAVEN_HOME="$WRAPPER_DIR/$DISTRIBUTION_NAME"

# Download Maven if not already present
if [ ! -d "$MAVEN_HOME" ]; then
  mkdir -p "$WRAPPER_DIR"
  echo "Downloading Maven from $DISTRIBUTION_URL"
  DOWNLOAD_PATH="$WRAPPER_DIR/maven-dist.zip"

  if command -v curl > /dev/null 2>&1; then
    curl -fsSL "$DISTRIBUTION_URL" -o "$DOWNLOAD_PATH"
  elif command -v wget > /dev/null 2>&1; then
    wget -q "$DISTRIBUTION_URL" -O "$DOWNLOAD_PATH"
  else
    echo "Error: curl or wget is required to download Maven." >&2
    exit 1
  fi

  echo "Unzipping Maven to $WRAPPER_DIR"
  unzip -q "$DOWNLOAD_PATH" -d "$WRAPPER_DIR"
  rm -f "$DOWNLOAD_PATH"
  echo "Maven downloaded."
fi

MAVEN_CMD="$MAVEN_HOME/bin/mvn"
if [ ! -f "$MAVEN_CMD" ]; then
  echo "Error: Maven binary not found at $MAVEN_CMD" >&2
  exit 1
fi

exec "$MAVEN_CMD" "$@"
