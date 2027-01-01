@echo off
title TetheringShare
set "TETHERING_SCRIPT=%~f0"
powershell -NoProfile -ExecutionPolicy Bypass -Command "$scriptText=[IO.File]::ReadAllText($env:TETHERING_SCRIPT,[Text.Encoding]::UTF8); Invoke-Expression $scriptText.Substring($scriptText.LastIndexOf('#TETHERING-SHARE#'))"
echo.
pause
exit /b
#TETHERING-SHARE#
# 한 번 실행하면 연결하고, 다시 실행하면 원래 설정으로 되돌린다. 현재 사용자의 프록시 설정만 바꾼다.
$guideUrl    = '{{GUIDE_URL}}'
$sharePacUrl = "$guideUrl/proxy.pac"
$settingsKey = 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Internet Settings'
$backupKey   = 'HKCU:\Software\TetheringShare'

function Read-SavedValue($registryKey, $valueName) {
    $registryItem = Get-ItemProperty -Path $registryKey -Name $valueName -ErrorAction SilentlyContinue
    if ($registryItem) { $registryItem.$valueName }
}

# 켜져 있는 프로그램들이 바뀐 설정을 바로 읽게 한다.
function Publish-ProxyChange {
    try {
        $optionFunction = '[DllImport("wininet.dll")] public static extern bool InternetSetOption(IntPtr handle, int option, IntPtr buffer, int length);'
        $internetApi = Add-Type -MemberDefinition $optionFunction -Name InternetApi -Namespace TetheringShare -PassThru
        [void]$internetApi::InternetSetOption([IntPtr]::Zero, 39, [IntPtr]::Zero, 0)
        [void]$internetApi::InternetSetOption([IntPtr]::Zero, 37, [IntPtr]::Zero, 0)
    } catch {
        Write-Host '브라우저를 껐다 켜면 적용됩니다.'
    }
}

function Test-SharingPhone {
    try {
        $statusRequest = [Net.WebRequest]::Create("$guideUrl/status")
        $statusRequest.Proxy = New-Object Net.WebProxy
        $statusRequest.Timeout = 5000
        $statusRequest.GetResponse().Close()
        $true
    } catch {
        $false
    }
}

if ((Read-SavedValue $settingsKey 'AutoConfigURL') -eq $sharePacUrl) {
    $previousPacUrl = Read-SavedValue $backupKey 'PreviousPacUrl'
    if ($previousPacUrl) {
        Set-ItemProperty -Path $settingsKey -Name AutoConfigURL -Value $previousPacUrl
    } else {
        Remove-ItemProperty -Path $settingsKey -Name AutoConfigURL
    }
    Remove-Item -Path $backupKey -ErrorAction SilentlyContinue
    Publish-ProxyChange
    Write-Host '테더링쉐어 연결을 껐습니다. 원래 설정으로 돌아갔습니다.' -ForegroundColor Yellow
} elseif (Test-SharingPhone) {
    $previousPacUrl = Read-SavedValue $settingsKey 'AutoConfigURL'
    [void](New-Item -Path $backupKey -Force)
    if ($previousPacUrl) {
        Set-ItemProperty -Path $backupKey -Name PreviousPacUrl -Value $previousPacUrl
    }
    Set-ItemProperty -Path $settingsKey -Name AutoConfigURL -Value $sharePacUrl
    Publish-ProxyChange
    Write-Host '테더링쉐어에 연결했습니다. 이제 인터넷을 쓸 수 있습니다.' -ForegroundColor Green
    Write-Host '다 쓴 뒤에는 이 파일을 한 번 더 실행해 끄세요.'
} else {
    Write-Host '테더링쉐어를 찾지 못했습니다. 이 PC가 테더링쉐어 Wi-Fi에 연결됐는지 확인하세요.' -ForegroundColor Red
}
