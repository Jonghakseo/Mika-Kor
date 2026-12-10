// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.cap.sandbox

/**
 * Packages installed in the runtime environment, roughly in these groups: Python and Node runtimes (along with packaging tools such as pip and npm); packages for handling documents and images
 * (everything that `apk:` in the skill script manifests needs is here, such as py3-pypdf for PDF text extraction, plus poppler-utils, py3-pillow and Chinese fonts);
 * common command-line tools (curl, zip, git, jq, etc.); and tzdata, needed to follow the phone's time zone. The list is the one below; the comment doesn't list each one.
 * All are in Alpine 3.22 main/community and are installed into the bundled runtime environment at build time
 * (WANT in tools/sandbox/build-runtime.py matches this; BundledRuntimeTest checks it).
 */
val SANDBOX_PACKAGES: List<String> = listOf(
    "python3", "nodejs", "npm", "py3-pillow", "py3-pypdf", "tzdata",
    "py3-pip", "py3-setuptools", "py3-wheel", "py3-packaging",
    "poppler-utils", "font-wqy-zenhei", "fontconfig",
    "curl", "unzip", "zip", "git", "jq",
)
