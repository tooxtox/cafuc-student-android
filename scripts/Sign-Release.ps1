# Sign the unsigned AGP release output without exposing a password to Gradle or command arguments.
[CmdletBinding()]
param(
    [Parameter(Mandatory=$true)][string]$UnsignedApk,
    [Parameter(Mandatory=$true)][string]$OutputApk,
    [string]$SdkRoot = $env:ANDROID_HOME,
    [string]$BuildToolsVersion = '34.0.0',
    [string]$SigningHome = (Join-Path $env:LOCALAPPDATA 'CAFUCStudent\ReleaseSigning')
)
$ErrorActionPreference = 'Stop'
if ($env:OS -ne 'Windows_NT') { throw 'This signing script requires Windows CurrentUser DPAPI.' }
if ([string]::IsNullOrWhiteSpace($SdkRoot)) { $SdkRoot = $env:ANDROID_SDK_ROOT }
if ([string]::IsNullOrWhiteSpace($SdkRoot)) { throw 'Specify -SdkRoot or ANDROID_HOME.' }
$key = Join-Path $SigningHome 'cafuc-release.p12'
$encrypted = Join-Path $SigningHome 'cafuc-release.password.dpapi'
if (-not (Test-Path -LiteralPath $key -PathType Leaf) -or
    -not (Test-Path -LiteralPath $encrypted -PathType Leaf)) {
    throw 'The publisher-specific key or DPAPI credential is missing. Recover the original rather than generating a new one for an update.'
}
$source = (Resolve-Path -LiteralPath $UnsignedApk).Path
$target = if ([IO.Path]::IsPathRooted($OutputApk)) {
    [IO.Path]::GetFullPath($OutputApk)
} else { [IO.Path]::GetFullPath((Join-Path (Get-Location).Path $OutputApk)) }
if ($source.Equals($target, [StringComparison]::OrdinalIgnoreCase)) { throw 'Input and output must differ.' }
if (Test-Path -LiteralPath $target) { throw 'Output already exists. Choose a new output path.' }
$tools = Join-Path $SdkRoot "build-tools\$BuildToolsVersion"
$zipalign = Join-Path $tools 'zipalign.exe'
$apksigner = Join-Path $tools 'apksigner.bat'
if (-not (Test-Path -LiteralPath $zipalign -PathType Leaf) -or
    -not (Test-Path -LiteralPath $apksigner -PathType Leaf)) { throw 'Android build-tools not found.' }
# DPAPI enforces user/machine ownership. The password is passed by environment to apksigner only.
$secure = ConvertTo-SecureString (Get-Content -LiteralPath $encrypted -Raw)
$bstr = [IntPtr]::Zero
$temp = Join-Path ([IO.Path]::GetTempPath()) ("cafuc-sign-" + [Guid]::NewGuid().ToString('N'))
$aligned = Join-Path $temp 'aligned.apk'
$signed = Join-Path $temp 'signed.apk'
try {
    New-Item -ItemType Directory -Path $temp | Out-Null
    & $zipalign -f -p 4 $source $aligned
    if ($LASTEXITCODE -ne 0) { throw 'zipalign failed.' }
    $bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
    $env:CAFUC_RELEASE_KEY_PASSWORD = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr)
    $signArgs = @('sign','--ks',$key,'--ks-type','PKCS12','--ks-key-alias','cafuc-release',
        '--ks-pass','env:CAFUC_RELEASE_KEY_PASSWORD','--key-pass','env:CAFUC_RELEASE_KEY_PASSWORD',
        '--out',$signed,$aligned)
    & $apksigner @signArgs
    if ($LASTEXITCODE -ne 0) { throw 'APK signing failed.' }
    Remove-Item Env:CAFUC_RELEASE_KEY_PASSWORD -ErrorAction SilentlyContinue
    $verification = & $apksigner verify --verbose --print-certs $signed
    if ($LASTEXITCODE -ne 0) { throw 'APK signature verification failed.' }
    $expected = (Get-Content -LiteralPath (Join-Path $PSScriptRoot 'release-certificate.sha256') -Raw).Trim().ToLowerInvariant()
    if ($expected -notmatch '^[a-f0-9]{64}$') { throw 'The pinned release certificate digest is invalid.' }
    $signers = @($verification | ForEach-Object {
        if ($_ -match '^Signer #\d+ certificate SHA-256 digest: ([a-fA-F0-9]{64})$') {
            $Matches[1].ToLowerInvariant()
        }
    })
    if ($signers.Count -ne 1 -or $signers[0] -ne $expected) {
        throw 'Release signature does not match the pinned publisher certificate. Do not publish this APK.'
    }
    $verification | Write-Output
    & $zipalign -c -p 4 $signed
    if ($LASTEXITCODE -ne 0) { throw 'Signed APK alignment verification failed.' }
    $parent = Split-Path -Parent $target
    New-Item -ItemType Directory -Path $parent -Force | Out-Null
    Copy-Item -LiteralPath $signed -Destination $target
    Write-Host "Verified release APK: $target"
}
finally {
    Remove-Item Env:CAFUC_RELEASE_KEY_PASSWORD -ErrorAction SilentlyContinue
    if ($bstr -ne [IntPtr]::Zero) { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr) }
    $secure.Dispose()
    # Only delete the exact temporary signing artifacts created by this invocation.
    foreach ($artifact in @($aligned,$signed,($signed + '.idsig'))) {
        if (Test-Path -LiteralPath $artifact -PathType Leaf) { Remove-Item -LiteralPath $artifact -Force }
    }
    if (Test-Path -LiteralPath $temp -PathType Container) { Remove-Item -LiteralPath $temp -ErrorAction SilentlyContinue }
}
