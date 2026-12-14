#!/bin/bash
## ./haveno-on-qubes/scripts/1.1-haveno-templatevm_maker.sh


function remote {
	if [[ -z $PACKAGE_URL || -z $FINGERPRINT ]]; then
	    printf "\nNo arguments provided!\n\nThis script requires two arguments to be provided:\nPackage URL & PGP Fingerprint\n\nPlease review documentation and try again.\n\nExiting now ...\n"
	    exit 1
	fi
	## Update & Upgrade
	apt update && apt upgrade -y


	## Install wget
	apt install -y wget


	## Function to print messages in blue:
	echo_blue() {
	  echo -e "\033[1;34m$1\033[0m"
	}


	# Function to print error messages in red:
	echo_red() {
	  echo -e "\033[0;31m$1\033[0m"
	}


	## Sweep for old release files
	rm *.asc desktop-*-SNAPSHOT-all.jar.SHA-256 haveno*


	## Define URL & PGP Fingerprint etc. vars:
	user_url=$PACKAGE_URL
	base_url=$(printf ${user_url} | awk -F'/' -v OFS='/' '{$NF=""}1')
	expected_fingerprint=$FINGERPRINT
	package_filename=$(awk -F'/' '{ print $NF }' <<< "$user_url")
	signature_filename="${package_filename}.sig"
	key_filename="$(printf "$expected_fingerprint" | tr -d ' ' | sed -E 's/.*(................)/\1/' )".asc
	wget_flags="--tries=10 --timeout=10 --waitretry=5 --retry-connrefused --show-progress"


	## Debug:
	printf "\nUser URL=$user_url\n"
	printf "\nBase URL=$base_url\n"
	printf "\nFingerprint=$expected_fingerprint\n"
	printf "\nPackage Name=$package_filename\n"
	printf "\nSig Filename=$signature_filename\n"
	printf "\nKey Filename=$key_filename\n"


	## Configure for tinyproxy:
	export https_proxy=http://127.0.0.1:8082


	## Download Haveno binary:
	echo_blue "Downloading Haveno from URL provided ..."
	wget "${wget_flags}" -cq "${user_url}" || { echo_red "Failed to download Haveno binary."; exit 1; }


	## Download Haveno signature file:
	echo_blue "Downloading Haveno signature ..."
	wget "${wget_flags}" -cq "${base_url}""${signature_filename}" || { echo_red "Failed to download Haveno signature."; exit 1; }


	## Download and import the GPG key:
	echo_blue "Downloading signing GPG key ..."
	key_search="0x$(echo "$expected_fingerprint" | tr -d ' ')"
	keyservers=(
		"https://keys.openpgp.org/pks/lookup?op=get&search=${key_search}"
		"https://keyserver.ubuntu.com/pks/lookup?op=get&search=${key_search}"
		"https://pgp.mit.edu/pks/lookup?op=get&search=${key_search}"
	)
	key_downloaded=false
	skipped_keys=()
	trap 'rm -f -- "${skipped_keys[@]}"' EXIT
	for keyserver in "${keyservers[@]}"; do
		echo_blue "  Trying ${keyserver%%/pks/*} ..."
		if wget "${wget_flags}" -qO "${key_filename}" "${keyserver}" && [ -s "${key_filename}" ]; then
			import_status=$(gpg --status-fd 1 --import "${key_filename}") || { echo_red "Failed to import GPG key."; exit 1; }
			## gpg can skip a key without a user ID and still exit 0:
			if [[ "${import_status}" != *IMPORT_OK* ]]; then
				skipped_key=$(mktemp) || exit 1
				skipped_keys+=("${skipped_key}")
				cp -- "${key_filename}" "${skipped_key}" || exit 1
				continue
			fi
			## Merge revocations and new subkeys once gpg has the full key:
			if [ "${#skipped_keys[@]}" -gt 0 ]; then
				gpg --import-options merge-only --import "${skipped_keys[@]}" || { echo_red "Failed to import GPG key."; exit 1; }
			fi
			key_downloaded=true
			break
		fi
	done
	[ "${key_downloaded}" = true ] || { echo_red "Failed to download or import GPG key from all keyservers."; exit 1; }


	## Refuse REVKEYSIG and KEYREVOKED, which needs the pgp trust model, because VALIDSIG also covers revoked keys
	## Check the primary fingerprint in field 12 even when a subkey signs:
	echo_blue "Verifying the signature of the downloaded file ..."
	if gpg_status=$(LC_ALL=C gpg --batch --trust-model pgp --status-fd 1 --digest-algo SHA256 --verify "${signature_filename}" "${package_filename}") &&
	    awk -v expected="${expected_fingerprint// /}" '
	        $1 != "[GNUPG:]" { next }
	        $2 == "NEWSIG" { signatures++ }
	        $2 == "REVKEYSIG" || $2 == "KEYREVOKED" { revoked++ }
	        $2 == "VALIDSIG" && NF >= 12 && $12 == toupper(expected) { matched++ }
	        END { exit (!signatures || revoked || matched != signatures) }
	    ' <<< "${gpg_status}"; then
	    mkdir -p /usr/share/desktop-directories;
	    else echo_red "Signature verification failed for the expected key: ${expected_fingerprint}" && sleep 5
	    exit 1;
	fi


	echo_blue "Haveno binaries have been successfully verified."


	# Install Haveno:
	echo_blue "Installing Haveno ..."
	apt install -y ./"${package_filename}" || { echo_red "Failed to install Haveno."; exit 1; }

	## Finalize
	echo_blue "Haveno TemplateVM installation and configuration complete."
	echo_blue "\nHappy Trading\!\n"
	printf "%s \n" "Press [ENTER] to complete ..."
	read ans
	#exit
	poweroff
}


function build {
	if [[ -z $JAVA_URL || -z $JAVA_SHA1 || -z $SOURCE_URL ]]; then
	    printf "\nNo arguments provided!\n\nThis script requires three argument to be provided:\n\nURL for Java 21 JDK Debian Package\n\nSHA1 Hash for Java 21 JDK Debian Package\n\nURL for Remote Git Source Repository\n\nPlease review documentation and try again.\n\nExiting now ...\n"
	    exit 1
	fi
	# Dependancies
	sudo apt install -y make git expect fakeroot binutils

	# Java
	curl -fsSLo jdk21.deb ${JAVA_URL}
	if [[ $(shasum ./jdk21.deb | awk '{ print $1 }') == ${JAVA_SHA1} ]] ; then printf $'SHA Hash IS valid!\n'; else printf $'WARNING: Bad Hash!\n' && exit; fi
	sudo apt install -y ./jdk21.deb

	# Build
	git clone --depth=1 $SOURCE_URL
	GIT_DIR=$(awk -F'/' '{ print $NF }' <<< "$SOURCE_URL")
	cd ${GIT_DIR}
	git checkout master
	sed -i 's|XMR_STAGENET|XMR_MAINNET|g' desktop/package/package.gradle
	./gradlew clean build --refresh-keys --refresh-dependencies

	# Package
	# Expect
	cat <<DONE >> /tmp/haveno_package_deb.exp
set send_slow {1 .1}
proc send {ignore arg} {
	sleep 1.1
	exp_send -s -- \$arg
}
set timeout -1
spawn ./gradlew packageInstallers --console=plain
match_max 100000
expect -exact ""
send -- "y\r"
expect -exact ""
send -- "y\r"
expect -exact ""
send -- "y\r"
expect -exact "app-image"
send -- \x03
expect eof
DONE

	# Package
	expect -f /tmp/haveno_package_deb.exp && find ./ -name '*.deb' -exec qvm-copy {} \;
	printf "\nHappy Trading!\n"

}

if ! [[ $# -eq 2 || $# -eq 3 ]] ; then
	printf "\nFor this script to function, user supplied arguments are required.\n\n"
	printf "\nPlease review documentation and try again.\n\n"
fi

if [[ $# -eq 2 ]] ; then
		PACKAGE_URL=$1
    FINGERPRINT=$2
    remote
fi

if [[ $# -eq 3 ]] ; then
    JAVA_URL=$1
    JAVA_SHA1=$2
    SOURCE_URL=$3
    build
fi
