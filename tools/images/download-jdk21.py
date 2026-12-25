# Copyright (c) 2026, Oracle and/or its affiliates.
# Licensed under the Universal Permissive License v 1.0 as shown at
# https://oss.oracle.com/licenses/upl.
"""Entry point for release workflows that stage the 14.1.2 compiler."""
from download_jdk import stage


if __name__ == "__main__":
    stage("21")
