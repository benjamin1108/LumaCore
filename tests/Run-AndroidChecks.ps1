# Build all regression checks offline: .\tests\Run-AndroidChecks.ps1
# Add -Device <adb-serial> to run against the freshly built APK on Android.
param([ValidatePattern('^[A-Za-z0-9_.:-]+$')][string]$Device, [string]$JavaHome)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot
$out = Join-Path $root 'build/android-checks'
$classes = Join-Path $out 'classes'
New-Item -ItemType Directory -Force $classes | Out-Null

# Resolve the project's real debug classpath, including Media3 and OkHttp.
$init = Join-Path $out 'classpath.gradle'
@'
gradle.projectsEvaluated {
    def app = gradle.rootProject.project(':app')
    app.tasks.register('androidCheckClasspath') {
        dependsOn app.tasks.named('assembleDebug')
        doLast {
            def compile = app.tasks.named('compileDebugJavaWithJavac').get()
            def out = new File(gradle.rootProject.buildDir, 'android-checks')
            new File(out, 'classpath.txt').text =
                (app.android.bootClasspath + compile.classpath.files + compile.destinationDirectory.get().asFile)
                    .collect { it.absolutePath }.join(File.pathSeparator)
            new File(out, 'sdk.txt').text = app.android.sdkDirectory.absolutePath
            new File(out, 'build-tools.txt').text = app.android.buildToolsVersion
        }
    }
}
'@ | Set-Content -Encoding ascii $init

Push-Location $root
$savedJavaHome = $env:JAVA_HOME
$savedGradleHome = $env:GRADLE_USER_HOME
$savedAndroidHome = $env:ANDROID_USER_HOME
try {
    $gradle = '.\gradlew.bat'
    if (Test-Path '.local-tools/gradle-8.13/bin/gradle.bat') {
        $gradle = '.\.local-tools/gradle-8.13/bin/gradle.bat'
    }
    if ($JavaHome) {
        $env:JAVA_HOME = (Resolve-Path $JavaHome).Path
    } elseif (Test-Path '.local-tools/jdk-17.0.2') {
        $env:JAVA_HOME = (Resolve-Path '.local-tools/jdk-17.0.2').Path
    }
    if (!$env:GRADLE_USER_HOME -and (Test-Path '.local-tools/gradle-cache')) {
        $env:GRADLE_USER_HOME = (Resolve-Path '.local-tools/gradle-cache').Path
    }
    if (!$env:ANDROID_USER_HOME -and (Test-Path '.local-tools/android-user')) {
        $env:ANDROID_USER_HOME = (Resolve-Path '.local-tools/android-user').Path
    }
    & $gradle --offline -q -I $init :app:androidCheckClasspath
    if ($LASTEXITCODE) { throw 'Unable to obtain the offline debug build and classpath.' }

    $cp = [IO.File]::ReadAllText((Join-Path $out 'classpath.txt'))
    $sdk = [IO.File]::ReadAllText((Join-Path $out 'sdk.txt'))
    $version = [IO.File]::ReadAllText((Join-Path $out 'build-tools.txt'))
    $javac = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin/javac.exe' } else { 'javac' }
    $jar = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin/jar.exe' } else { 'jar' }
    $sources = @('AndroidChecks.java', 'CloudLoginChecks.java', 'XunleiRefreshChecks.java', 'AudioTrackChecks.java', 'FolderMediaChecks.java', 'BrowserEntryChecks.java', 'PosterMetadataChecks.java', 'PosterSubtitleMatcherChecks.java', 'PosterWallTitleChecks.java', 'PosterLibraryChecks.java', 'PosterExtrasChecks.java', 'PosterClipChecks.java', 'BluRayPlaylistChecks.java', 'DiscImageChecks.java', 'DiscTransportChecks.java', 'QuarkFolderChecks.java', 'ParallelRangeChecks.java', 'SubtitleSearchChecks.java', 'SidecarSubtitleChecks.java', 'SubtitleMemoryChecks.java', 'WatchArtworkChecks.java') |
        ForEach-Object { Join-Path $PSScriptRoot $_ }
    & $javac --release 8 -encoding UTF-8 -classpath $cp -d $classes @sources
    if ($LASTEXITCODE) { throw 'Java compilation failed.' }
    $inputJar = Join-Path $out 'checks-classes.jar'
    & $jar cf $inputJar -C $classes .
    if ($LASTEXITCODE) { throw 'Unable to package test classes.' }
    $checkJar = Join-Path $out 'android-checks.jar'
    $android = $cp.Split([IO.Path]::PathSeparator) | Where-Object { (Split-Path $_ -Leaf) -eq 'android.jar' } | Select-Object -First 1
    $libs = @(foreach ($entry in $cp.Split([IO.Path]::PathSeparator)) {
        if ($entry -ne $android -and (Test-Path -LiteralPath $entry)) { '--classpath'; $entry }
    })
    & (Join-Path $sdk "build-tools/$version/d8.bat") --min-api 23 --lib $android @libs --output $checkJar $inputJar
    if ($LASTEXITCODE) { throw 'DEX compilation failed.' }
    Write-Output "Built $checkJar"
    if (!$Device) { return }

    $adb = Join-Path $sdk 'platform-tools/adb.exe'
    $remote = '/data/local/tmp/luma-checks-' + [guid]::NewGuid().ToString('N')
    function Run-Adb([string[]]$Arguments) {
        & $adb -s $Device @Arguments
        if ($LASTEXITCODE) { throw "ADB failed ($LASTEXITCODE)." }
    }
    Run-Adb @('shell', 'mkdir', $remote)
    try {
        Run-Adb @('push', $checkJar, "$remote/checks.jar")
        Run-Adb @('push', 'app/build/outputs/apk/debug/app-debug.apk', "$remote/app.apk")
        Run-Adb @('shell', 'chmod', '444', "$remote/checks.jar", "$remote/app.apk")
        Run-Adb @('shell', "CLASSPATH=$remote/checks.jar:$remote/app.apk", 'app_process', '/',
                'dev.luma.tv.AndroidChecks', "$remote/cache")
    } finally {
        Run-Adb @('shell', 'rm', '-rf', $remote)
    }
} finally {
    $env:JAVA_HOME = $savedJavaHome
    $env:GRADLE_USER_HOME = $savedGradleHome
    $env:ANDROID_USER_HOME = $savedAndroidHome
    Pop-Location
}
