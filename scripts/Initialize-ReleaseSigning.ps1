# Create the project's long-lived release key once, on the publisher's Windows account.
# The password is generated with a cryptographic RNG and protected by CurrentUser DPAPI.
# Never publish, upload, or copy the signing files into the repository.
[CmdletBinding()]
param(
    [string]$SigningHome = (Join-Path $env:LOCALAPPDATA 'CAFUCStudent\ReleaseSigning')
)
$ErrorActionPreference = 'Stop'
if ($env:OS -ne 'Windows_NT') { throw 'This initializer requires Windows CurrentUser DPAPI.' }
$SigningHome = [IO.Path]::GetFullPath($SigningHome)
$repository = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path.TrimEnd('\')
if ($SigningHome.Equals($repository, [StringComparison]::OrdinalIgnoreCase) -or
    $SigningHome.StartsWith($repository + '\', [StringComparison]::OrdinalIgnoreCase)) {
    throw 'The release key must be created outside this source repository.'
}
$key = Join-Path $SigningHome 'cafuc-release.p12'
$protected = Join-Path $SigningHome 'cafuc-release.password.dpapi'
if ((Test-Path -LiteralPath $key) -or (Test-Path -LiteralPath $protected)) {
    throw 'Signing material already exists. Reuse it; do not recreate an installed app signing key.'
}
New-Item -ItemType Directory -Path $SigningHome -Force | Out-Null
# The owner and LocalSystem may access the private directory; inherited broad ACLs are removed.
$identity = [Security.Principal.WindowsIdentity]::GetCurrent().User
$system = [Security.Principal.SecurityIdentifier]::new('S-1-5-18')
$acl = [Security.AccessControl.DirectorySecurity]::new()
$acl.SetAccessRuleProtection($true, $false)
$acl.SetOwner($identity)
$inherit = [Security.AccessControl.InheritanceFlags]'ContainerInherit,ObjectInherit'
foreach ($sid in @($identity, $system)) {
    $rule = [Security.AccessControl.FileSystemAccessRule]::new($sid,
        [Security.AccessControl.FileSystemRights]::FullControl, $inherit,
        [Security.AccessControl.PropagationFlags]::None,
        [Security.AccessControl.AccessControlType]::Allow)
    $acl.AddAccessRule($rule)
}
Set-Acl -LiteralPath $SigningHome -AclObject $acl
$bytes = [byte[]]::new(48)
$rng = [Security.Cryptography.RandomNumberGenerator]::Create()
$secret = $null
try {
    $rng.GetBytes($bytes)
    $secret = ConvertTo-SecureString ([Convert]::ToBase64String($bytes)) -AsPlainText -Force
    # The encrypted text is bound to this Windows account and machine, not a plaintext password.
    $secret | ConvertFrom-SecureString | Set-Content -LiteralPath $protected -Encoding ascii -NoNewline
    $env:CAFUC_RELEASE_KEY_PASSWORD = [Convert]::ToBase64String($bytes)
    $keytool = (Get-Command keytool.exe -ErrorAction Stop).Source
    $generate = @('-genkeypair','-noprompt','-keystore',$key,'-storetype','PKCS12','-alias','cafuc-release',
        '-keyalg','RSA','-keysize','3072','-sigalg','SHA256withRSA','-validity','10000',
        '-dname','CN=CAFUC Student Release,O=Personal Development',
        '-storepass:env','CAFUC_RELEASE_KEY_PASSWORD','-keypass:env','CAFUC_RELEASE_KEY_PASSWORD')
    & $keytool @generate
    if ($LASTEXITCODE -ne 0) { throw 'Key tool failed. Preserve any generated material and diagnose before retrying.' }
    $inspect = @('-list','-keystore',$key,'-storetype','PKCS12','-alias','cafuc-release',
        '-storepass:env','CAFUC_RELEASE_KEY_PASSWORD')
    & $keytool @inspect
    if ($LASTEXITCODE -ne 0) { throw 'Unable to verify the generated alias.' }
    Write-Host 'Project-specific release key initialized. Keep both files private under this Windows account.'
}
finally {
    Remove-Item Env:CAFUC_RELEASE_KEY_PASSWORD -ErrorAction SilentlyContinue
    [Array]::Clear($bytes, 0, $bytes.Length)
    if ($null -ne $secret) { $secret.Dispose() }
    $rng.Dispose()
}
