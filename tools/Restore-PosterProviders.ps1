#requires -Version 5.1
<#
.SYNOPSIS
Save poster-provider credentials for this Windows user and restore them to a LumaCore debug installation.
.EXAMPLE
.\tools\Restore-PosterProviders.ps1 -Save -SaveOnly
.EXAMPLE
.\tools\Restore-PosterProviders.ps1 -Device 192.168.1.20:5555 -AdbServerPort 5041
.DESCRIPTION
-Save prompts with masked input. -SaveFromStdin accepts UTF-8 JSON from another local process.
Omitted and blank fields retain the saved values. Fanart project and personal keys are separate.
The vault is %LOCALAPPDATA%\LumaCore\poster-providers.dpapi, protected with DPAPI CurrentUser.
Restoring requires an authorized ADB connection to the specified TV and a debuggable dev.luma.tv APK.
#>
[CmdletBinding()]
param(
    [ValidatePattern('^[a-zA-Z0-9_.:\[\]-]+$')][string]$Device,
    [ValidateRange(1,65535)][int]$AdbServerPort = 5037,
    [string]$AdbPath,
    [switch]$Save,
    [switch]$SaveFromStdin,
    [switch]$SaveOnly
)
$ErrorActionPreference = 'Stop'
if ($env:OS -ne 'Windows_NT') { throw 'This vault requires Windows DPAPI.' }
if ($Save -and $SaveFromStdin) { throw 'Choose masked input or redirected input.' }
if ($SaveOnly -and !($Save -or $SaveFromStdin)) { throw '-SaveOnly requires a save input.' }
if (!$SaveOnly -and !$Device) { throw 'Supply the authorized TV serial using -Device.' }
if ($SaveFromStdin -and ![Console]::IsInputRedirected) { throw 'Supply JSON over a private redirected input stream.' }

if (!('System.Security.Cryptography.ProtectedData' -as [type])) { Add-Type -AssemblyName System.Security }
if (!('System.Runtime.Serialization.Json.JsonReaderWriterFactory' -as [type])) { Add-Type -AssemblyName System.Runtime.Serialization }
$fields = [ordered]@{
    tmdbToken = 'TMDB API read access token'
    fanartKey = 'Fanart.tv project API key'
    fanartClientKey = 'Fanart.tv personal/client key'
    omdbKey = 'OMDb API key'
}
$vaultDir = Join-Path $env:LOCALAPPDATA 'LumaCore'
$vault = Join-Path $vaultDir 'poster-providers.dpapi'

function Read-ProviderJson([byte[]]$Data) {
    try {
        if (!$Data -or $Data.Length -gt 32768) { throw 'size' }
        $encoding = New-Object Text.UTF8Encoding($false,$true)
        $text = $encoding.GetString($Data).Trim()
        if (!$text.StartsWith('{') -or !$text.EndsWith('}')) { throw 'object' }
        # Parse in .NET so credential text never becomes a PowerShell JSON cmdlet argument.
        $reader = [Runtime.Serialization.Json.JsonReaderWriterFactory]::CreateJsonReader(
            $Data,[Xml.XmlDictionaryReaderQuotas]::Max)
        $document = New-Object Xml.XmlDocument
        $document.Load($reader)
        $root = $document.DocumentElement
        if ($root.GetAttribute('type') -ne 'object') { throw 'object' }
        $result = @{}
        foreach ($property in $root.ChildNodes) {
            if ($property.LocalName -cnotin $fields.Keys -or $property.GetAttribute('type') -ne 'string') { throw 'field' }
            if ($result.ContainsKey($property.LocalName)) { throw 'duplicate' }
            $value = $property.InnerText.Trim()
            if ($value.Length -gt 4096 -or $value -cmatch '[^!-~]') { throw 'value' }
            if ($value.Length) { $result[$property.LocalName] = $value }
        }
        return $result
    } catch { throw 'Invalid provider credential data. Supply a JSON object with supported credential fields.' }
    finally { if ($null -ne $reader) { $reader.Dispose() } }
}

function Encode-ProviderJson([hashtable]$Values) {
    $dictionary = New-Object 'System.Collections.Generic.Dictionary[string,string]'
    foreach ($key in $Values.Keys) { $dictionary.Add($key,$Values[$key]) }
    $settings = New-Object Runtime.Serialization.Json.DataContractJsonSerializerSettings
    $settings.UseSimpleDictionaryFormat = $true
    $serializer = [Runtime.Serialization.Json.DataContractJsonSerializer]::new($dictionary.GetType(),$settings)
    $stream = New-Object IO.MemoryStream
    try {
        $serializer.WriteObject($stream,$dictionary)
        return ,$stream.ToArray()
    } finally {
        [Array]::Clear($stream.GetBuffer(),0,$stream.Capacity)
        $stream.Dispose()
    }
}

function Read-Vault {
    if (![IO.File]::Exists($vault)) { return @{} }
    try {
        $data = [Security.Cryptography.ProtectedData]::Unprotect(
            [IO.File]::ReadAllBytes($vault), $null, [Security.Cryptography.DataProtectionScope]::CurrentUser)
        return Read-ProviderJson $data
    } catch { throw 'The saved credentials could not be opened under this Windows account.' }
    finally { if ($null -ne $data) { [Array]::Clear($data,0,$data.Length) } }
}

function Save-Vault([byte[]]$Data) {
    $cipher = [Security.Cryptography.ProtectedData]::Protect($Data,$null,[Security.Cryptography.DataProtectionScope]::CurrentUser)
    [void][IO.Directory]::CreateDirectory($vaultDir)
    $temporary = Join-Path $vaultDir ([Guid]::NewGuid().ToString('N') + '.dpapi.tmp')
    try {
        [IO.File]::WriteAllBytes($temporary,$cipher)
        if ([IO.File]::Exists($vault)) {
            [IO.File]::Replace($temporary,$vault,[System.Management.Automation.Language.NullString]::Value)
        } else { [IO.File]::Move($temporary,$vault) }
    } finally { if ([IO.File]::Exists($temporary)) { [IO.File]::Delete($temporary) } }
}

function Read-PrivateInput {
    $stream = [Console]::OpenStandardInput()
    $buffer = New-Object byte[] 32769
    $count = 0
    try {
        while ($count -lt $buffer.Length) {
            $read = $stream.Read($buffer,$count,$buffer.Length-$count)
            if ($read -eq 0) { break }
            $count += $read
        }
        if ($count -eq 0 -or $count -gt 32768) { throw 'Invalid input length.' }
        $data = New-Object byte[] $count
        [Array]::Copy($buffer,$data,$count)
        return Read-ProviderJson $data
    } finally {
        [Array]::Clear($buffer,0,$buffer.Length)
        if ($null -ne $data) { [Array]::Clear($data,0,$data.Length) }
        $stream.Dispose()
    }
}

function Read-MaskedInput {
    $result = @{}
    foreach ($name in $fields.Keys) {
        $secure = Read-Host -AsSecureString ($fields[$name] + ' (Enter to keep or skip)')
        $bstr = [IntPtr]::Zero
        try {
            if ($secure.Length -eq 0) { continue }
            $bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
            $value = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr).Trim()
            if ($value.Length -gt 4096 -or $value -cmatch '[^!-~]') { throw 'Invalid credential format.' }
            if ($value.Length) { $result[$name] = $value }
        } finally {
            if ($bstr -ne [IntPtr]::Zero) { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr) }
            $secure.Dispose()
        }
    }
    return $result
}

function Find-Adb {
    if ($AdbPath) { return (Get-Item -LiteralPath $AdbPath).FullName }
    $stock = Join-Path (Split-Path $PSScriptRoot) '.local-tools\sdk\platform-tools\adb.exe'
    if ([IO.File]::Exists($stock)) { return $stock }
    foreach ($sdk in @($env:ANDROID_HOME,$env:ANDROID_SDK_ROOT)) {
        if ($sdk) {
            $path = Join-Path $sdk 'platform-tools\adb.exe'
            if ([IO.File]::Exists($path)) { return $path }
        }
    }
    return (Get-Command -Name adb.exe -CommandType Application -ErrorAction Stop | Select-Object -First 1).Source
}

function Invoke-PrivateAdb([string[]]$Command, [byte[]]$Data, [switch]$AllowFailure) {
    $argv = @('-H','127.0.0.1','-P',"$AdbServerPort",'-s',$Device) + $Command
    $start = New-Object Diagnostics.ProcessStartInfo
    $start.FileName = $adbExe
    # These arguments are fixed commands, validated serials, and generated file names.
    $start.Arguments = (($argv | ForEach-Object { '"' + $_ + '"' }) -join ' ')
    $start.UseShellExecute = $false
    $start.CreateNoWindow = $true
    $start.RedirectStandardInput = $true
    $start.RedirectStandardOutput = $true
    $start.RedirectStandardError = $true
    $start.EnvironmentVariables.Remove('ADB_TRACE')
    $process = New-Object Diagnostics.Process
    $process.StartInfo = $start
    $launched = $false
    try {
        $launched = $process.Start()
        $stdout = $process.StandardOutput.ReadToEndAsync()
        $stderr = $process.StandardError.ReadToEndAsync()
        if ($null -ne $Data -and $Data.Length) {
            $write = $process.StandardInput.BaseStream.WriteAsync($Data,0,$Data.Length)
            if (!$write.Wait(15000)) { throw 'ADB input timed out.' }
        }
        $process.StandardInput.BaseStream.Close()
        if (!$process.WaitForExit(15000)) { throw 'ADB transport timed out.' }
        $output = $stdout.GetAwaiter().GetResult()
        [void]$stderr.GetAwaiter().GetResult()
        if ($process.ExitCode -ne 0) {
            if ($AllowFailure) { return '' }
            throw 'ADB command failed.'
        }
        return $output.Trim()
    } finally {
        if ($launched -and !$process.HasExited) { $process.Kill() }
        $process.Dispose()
    }
}

function Restore-ToDevice([byte[]]$Data) {
    $adbExe = Find-Adb
    $package = 'dev.luma.tv'
    $runAs = @('shell','run-as',$package)
    $import = 'files/poster-providers-import.json'
    $receipt = 'files/poster-providers-import.result'
    $requestId = [Guid]::NewGuid().ToString('N')
    $part = 'files/.poster-providers-' + $requestId + '.part'
    if ((Invoke-PrivateAdb @('get-state') -AllowFailure) -ne 'device') { throw 'The specified TV is not connected and authorized.' }
    if ((Invoke-PrivateAdb ($runAs + @('id','-u')) -AllowFailure) -notmatch '^\d+$') {
        throw 'Install the matching LumaCore debug APK before restoring credentials.'
    }
    $published = $false
    try {
        [void](Invoke-PrivateAdb ($runAs + @('mkdir','-p','files')))
        # shell -T waits for the remote exit status on older adbd versions. Keep the
        # redirection inside run-as, with the validated, single-line JSON on stdin.
        [void](Invoke-PrivateAdb @('shell','-T','run-as',$package,'sh','-c',("'umask 077; cat > " + $part + "'")) $Data)
        $size = Invoke-PrivateAdb ($runAs + @('stat','-c','%s',$part)) -AllowFailure
        if ($size -cne [string]$Data.Length) {
            throw 'The private import transfer was incomplete.'
        }
        [void](Invoke-PrivateAdb ($runAs + @('rm','-f',$receipt)))
        [void](Invoke-PrivateAdb ($runAs + @('mv',$part,$import)))
        $published = $true
        [void](Invoke-PrivateAdb @('shell','input','keyevent','KEYCODE_WAKEUP'))
        # A distinct intent reaches onNewIntent even when the launcher task is already in front.
        [void](Invoke-PrivateAdb @('shell','am','start','--activity-single-top',
            '-a','dev.luma.tv.RESTORE_POSTER_PROVIDERS','-d',('luma-restore://request/' + $requestId),
            '-n','dev.luma.tv/.MainActivity'))
        $deadline = [DateTime]::UtcNow.AddSeconds(20)
        do {
            $answer = Invoke-PrivateAdb ($runAs + @('cat',$receipt)) -AllowFailure
            if ($answer -ceq 'ok') {
                [void](Invoke-PrivateAdb ($runAs + @('sh','-c',"'test ! -e files/poster-providers-import.json'")))
                Write-Output 'LumaCore confirmed credential import.'
                return
            }
            if ($answer -ceq 'error') { throw 'LumaCore rejected the import. Update the debug APK and retry.' }
            Start-Sleep -Milliseconds 300
        } while ([DateTime]::UtcNow -lt $deadline)
        throw 'No import confirmation. Update the debug APK, unlock the TV, and retry.'
    } finally {
        $cleanup = @('rm','-f',$part)
        if ($published) { $cleanup += $import }
        [void](Invoke-PrivateAdb ($runAs + $cleanup) -AllowFailure)
    }
}

$sid = [Security.Principal.WindowsIdentity]::GetCurrent().User.Value
$lock = New-Object Threading.Mutex($false,("Local\LumaCore-PosterProviders-" + $sid))
$locked = $false
try {
    # Prompt before taking the lock so the owner can paste a key at their own pace.
    $updates = @{}
    if ($SaveFromStdin) { $updates = Read-PrivateInput }
    elseif ($Save) { $updates = Read-MaskedInput }
    try { $locked = $lock.WaitOne(30000) }
    catch [Threading.AbandonedMutexException] { $locked = $true }
    if (!$locked) { throw 'Another provider restore is in progress.' }
    $keys = Read-Vault
    foreach ($field in $updates.Keys) { $keys[$field] = $updates[$field] }
    if (!$keys.Count) { throw 'No saved credentials. Use -Save to enter them.' }
    $payload = Encode-ProviderJson $keys
    if ($payload.Length -gt 32768) { throw 'The encoded provider configuration exceeds the TV import limit.' }
    if ($Save -or $SaveFromStdin) {
        Save-Vault $payload
        Write-Output 'Saved provider credentials for this Windows user.'
    }
    if (!$SaveOnly) { Restore-ToDevice $payload }
} finally {
    if ($null -ne $payload) { [Array]::Clear($payload,0,$payload.Length) }
    if ($locked) { $lock.ReleaseMutex() }
    $lock.Dispose()
}
