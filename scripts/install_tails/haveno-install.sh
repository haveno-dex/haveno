#!/bin/bash


# This script facilitates the setup and installation of the Haveno application on Tails OS.
#
# FUNCTIONAL OVERVIEW:
# - Creating necessary persistent directories and copying utility files.
# - Downloading Haveno binary, signature file, and GPG key for verification.
# - Importing and verifying the GPG key to ensure the authenticity of the download.
# - Setting up desktop icons in both local and persistent directories.


# Function to print messages in blue
echo_blue() {
  echo -e "\033[1;34m$1\033[0m"
}


# Function to print error messages in red
echo_red() {
  echo -e "\033[0;31m$1\033[0m"
}


# Define version and file locations
user_url=$1
base_url=$(printf ${user_url} | awk -F'/' -v OFS='/' '{$NF=""}1')
expected_fingerprint=$2
binary_filename=$(awk -F'/' '{ print $NF }' <<< "$user_url")
package_filename="haveno.deb"
signature_filename="${binary_filename}.sig"
key_filename="$(printf "$expected_fingerprint" | tr -d ' ' | sed -E 's/.*(................)/\1/' )".asc
assets_dir="/tmp/assets"
persistence_dir="/home/amnesia/Persistent"
app_dir="${persistence_dir}/haveno/App"
data_dir="${persistence_dir}/haveno/Data"
install_dir="${persistence_dir}/haveno/Install"
dotfiles_dir="/live/persistence/TailsData_unlocked/dotfiles"
persistent_desktop_dir="$dotfiles_dir/.local/share/applications"
local_desktop_dir="/home/amnesia/.local/share/applications"
wget_flags="--tries=10 --timeout=10 --waitretry=5 --retry-connrefused --show-progress"


# Keep unverified downloads out of the directory the launcher installs from
[ ! . -ef "${install_dir}" ] || { echo_red "Run this script from a directory other than ${install_dir}"; exit 1; }


# Create temp location for downloads
echo_blue "Creating temporary directory for Haveno resources ..."
mkdir -p "${assets_dir}" || { echo_red "Failed to create directory ${assets_dir}"; exit 1; }


# Download resources
echo_blue "Downloading resources for Haveno on Tails ..."
wget "${wget_flags}" -cqP "${assets_dir}" https://github.com/haveno-dex/haveno/raw/master/scripts/install_tails/assets/exec.sh || { echo_red "Failed to download resource (exec.sh)."; exit 1; }
wget "${wget_flags}" -cqP "${assets_dir}" https://github.com/haveno-dex/haveno/raw/master/scripts/install_tails/assets/install.sh || { echo_red "Failed to download resource (install.sh)."; exit 1; }
wget "${wget_flags}" -cqP "${assets_dir}" https://github.com/haveno-dex/haveno/raw/master/scripts/install_tails/assets/haveno.desktop || { echo_red "Failed to resource (haveno.desktop)."; exit 1; }
wget "${wget_flags}" -cqP "${assets_dir}" https://raw.githubusercontent.com/haveno-dex/haveno/master/scripts/install_tails/assets/icon.png || { echo_red "Failed to download resource (icon.png)."; exit 1; }
wget "${wget_flags}" -cqP "${assets_dir}" https://github.com/haveno-dex/haveno/raw/master/scripts/install_tails/assets/haveno.yml || { echo_red "Failed to download resource (haveno.yml)."; exit 1; }


# Create persistent directory
echo_blue "Creating persistent directory for Haveno ..."
mkdir -p "${app_dir}" || { echo_red "Failed to create directory ${app_dir}"; exit 1; }


# Copy utility files to persistent storage and make scripts executable
echo_blue "Copying haveno utility files to persistent storage ..."
rsync -av "${assets_dir}/" "${app_dir}/utils/" || { echo_red "Failed to rsync files to ${app_dir}/utils/"; exit 1; }
find "${app_dir}/utils/" -type f -name "*.sh" -exec chmod +x {} \; || { echo_red "Failed to make scripts executable"; exit 1; }


echo_blue "Creating desktop menu icon ..."
# Create desktop directories
mkdir -p "${local_desktop_dir}"
mkdir -p "${persistent_desktop_dir}"


# Copy .desktop file to persistent directory
cp "${assets_dir}/haveno.desktop" "${persistent_desktop_dir}"  || { echo_red "Failed to copy .desktop file to persistent directory $persistent_desktop_dir"; exit 1; }


# Create a symbolic link to it in the local .desktop directory, if it doesn't exist
if [ ! -L "${local_desktop_dir}/haveno.desktop" ]; then
    ln -s "${persistent_desktop_dir}/haveno.desktop" "${local_desktop_dir}/haveno.desktop" || { echo_red "Failed to create symbolic link for .desktop file"; exit 1; }
fi


# Download Haveno binary
echo_blue "Downloading Haveno from URL provided ..."
wget "${wget_flags}" -cq "${user_url}" || { echo_red "Failed to download Haveno binary."; exit 1; }


# Download Haveno signature file
echo_blue "Downloading Haveno signature ..."
wget "${wget_flags}" -cq "${base_url}""${signature_filename}" || { echo_red "Failed to download Haveno signature."; exit 1; }


# Download and import the GPG key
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
    # gpg can skip a key without a user ID and still exit 0
    if [[ "${import_status}" != *IMPORT_OK* ]]; then
      skipped_key=$(mktemp) || exit 1
      skipped_keys+=("${skipped_key}")
      cp -- "${key_filename}" "${skipped_key}" || exit 1
      continue
    fi
    # Merge revocations and new subkeys once gpg has the full key
    if [ "${#skipped_keys[@]}" -gt 0 ]; then
      gpg --import-options merge-only --import "${skipped_keys[@]}" || { echo_red "Failed to import GPG key."; exit 1; }
    fi
    key_downloaded=true
    break
  fi
done
[ "${key_downloaded}" = true ] || { echo_red "Failed to download or import GPG key from all keyservers."; exit 1; }


# Refuse REVKEYSIG and KEYREVOKED, which needs the pgp trust model, because VALIDSIG also covers revoked keys
# Check the primary fingerprint in field 12 even when a subkey signs
echo_blue "Verifying the signature of the downloaded file ..."
if gpg_status=$(LC_ALL=C gpg --batch --trust-model pgp --status-fd 1 --digest-algo SHA256 --verify "${signature_filename}" "${binary_filename}") &&
    awk -v expected="${expected_fingerprint// /}" '
        $1 != "[GNUPG:]" { next }
        $2 == "NEWSIG" { signatures++ }
        $2 == "REVKEYSIG" || $2 == "KEYREVOKED" { revoked++ }
        $2 == "VALIDSIG" && NF >= 12 && $12 == toupper(expected) { matched++ }
        END { exit (!signatures || revoked || matched != signatures) }
    ' <<< "${gpg_status}"; then
    echo_blue "Haveno binaries have been successfully verified."
else
    echo_red "Signature verification failed for the expected key: ${expected_fingerprint}"
    exit 1
fi


# Move the binary and its signature to the persistent directory
mkdir -p "${install_dir}"


# Delete old Haveno binaries
#rm -f "${install_dir}/"*.deb*
mv -T "${binary_filename}" "${install_dir}/${package_filename}" && mv "${key_filename}" "${signature_filename}" "${install_dir}" || { echo_red "Failed to move files to ${install_dir}"; exit 1; }
echo_blue "Files moved to persistent directory ${install_dir}"


# Remove stale resources
rm -rf "${assets_dir}"


# Completed confirmation
echo_blue "Haveno installation setup completed successfully."
