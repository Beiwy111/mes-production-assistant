param([Parameter(Mandatory=$true)][string]$Stage,[switch]$WithGraph,[switch]$WithGraphSync,[switch]$WithMonitoring,
      [switch]$Defense,[string]$Release)
$ErrorActionPreference='Stop'
$repositoryRoot=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..'))
$trainingRoot=[IO.Path]::GetFullPath($Stage)
$settings=Get-Content -LiteralPath "$trainingRoot\stack-private.json" -Raw|ConvertFrom-Json
if($settings.project -ne 'mes-training-20261130' -or $settings.database -ne 'mes_training'){throw 'Isolated training project required'}
foreach($file in 'stack.env','assistant-gateway.env','assistant-runtime.env','nginx-active.conf','frontend/index.html'){if(!(Test-Path -LiteralPath (Join-Path $trainingRoot $file))){throw "Training setup incomplete: $file"}}
$arguments=@('compose','--env-file',"$trainingRoot/stack.env",'-f',"$repositoryRoot/backend/deploy/training/compose.yaml",'--profile','apps','--profile','assistant')
if($Defense -or (Test-Path -LiteralPath "$trainingRoot/defense-private.env")){
    $options=@('--stage',$trainingRoot)
    if($Release){$options+=@('--release',$Release)}
    python "$PSScriptRoot/start-defense.py" @options
    if($LASTEXITCODE){throw 'Defense readiness failed. Check the named service before presenting.'}
    Start-Process -WindowStyle Hidden -FilePath python -ArgumentList @("`"$PSScriptRoot/monitor-sampler.py`"", '--stage', "`"$trainingRoot`"")
    return
}
if($WithGraphSync){$arguments+=@('-f',"$repositoryRoot/backend/deploy/training/graph-sync.yaml")}
if($WithMonitoring){
    $monitorEnv=Join-Path $trainingRoot 'operations-private.env'
    if(!(Test-Path -LiteralPath $monitorEnv)){
        $secret=New-Object byte[] 32
        $rng=[Security.Cryptography.RandomNumberGenerator]::Create()
        try{$rng.GetBytes($secret)}finally{$rng.Dispose()}
        $value=([BitConverter]::ToString($secret)).Replace('-','').ToLowerInvariant()
        $file=[IO.File]::Open($monitorEnv,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
        try{$bytes=[Text.Encoding]::UTF8.GetBytes("OPS_MONITOR_TOKEN=$value`nTRAINING_GRAPH_MONITOR_LOG=/logs/graph/graph-sync.jsonl`n");$file.Write($bytes,0,$bytes.Length)}finally{$file.Dispose()}
    }
    $arguments+=@('--env-file',$monitorEnv,'-f',"$repositoryRoot/backend/deploy/training/operations-monitor.yaml")
}
if($WithGraph -or $WithGraphSync){if(!$settings.neo4jPassword -or $settings.neo4jPassword.Length -lt 32){throw 'Configure the dedicated graph first with prepare-graph.py'};$arguments+=@('--profile','graph')}
$arguments+=@('up','-d','--wait','--wait-timeout','180')
if($WithGraphSync -or $WithMonitoring){$arguments+='--build'}
& docker @arguments
if($LASTEXITCODE -ne 0){throw 'Training service startup incomplete; inspect only this Compose project logs'}
'MES training: http://127.0.0.1:28090 ; original development ports were not changed.'
