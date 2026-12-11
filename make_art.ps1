# Generates the TV banner (320x180) and launcher icon (192x192) into proj/res.
# Design: white power symbol, "VPN Key" title, "for Windscribe." subtitle.
Add-Type -AssemblyName System.Drawing
$out = Join-Path $PSScriptRoot "proj\res\drawable-xhdpi"
New-Item -ItemType Directory -Force $out | Out-Null

$navy1 = [System.Drawing.Color]::FromArgb(255, 20, 50, 95)
$navy2 = [System.Drawing.Color]::FromArgb(255, 10, 22, 44)
$green = [System.Drawing.Color]::FromArgb(255, 96, 220, 120)
$white = [System.Drawing.Brushes]::White

# Power symbol: open ring with a bar through the gap at the top, centred on (cx, cy).
function Draw-Power($g, [int]$cx, [int]$cy, [int]$rad, [int]$stroke) {
    $pen = New-Object System.Drawing.Pen ([System.Drawing.Color]::White), $stroke
    $pen.StartCap = "Round"; $pen.EndCap = "Round"
    $g.DrawArc($pen, ($cx - $rad), ($cy - $rad), ($rad * 2), ($rad * 2), -55, 290)
    $g.DrawLine($pen, $cx, ($cy - $rad - 3), $cx, $cy)
}

function New-Banner([string]$path) {
    $bmp = New-Object System.Drawing.Bitmap 320, 180
    $g = [System.Drawing.Graphics]::FromImage($bmp)
    $g.SmoothingMode = "AntiAlias"; $g.TextRenderingHint = "AntiAliasGridFit"
    $rect = New-Object System.Drawing.Rectangle 0, 0, 320, 180
    $bg = New-Object System.Drawing.Drawing2D.LinearGradientBrush $rect, $navy1, $navy2, 60
    $g.FillRectangle($bg, $rect)

    $f1 = New-Object System.Drawing.Font "Segoe UI", 22, ([System.Drawing.FontStyle]::Bold)
    $f2 = New-Object System.Drawing.Font "Segoe UI", 12
    $grey = New-Object System.Drawing.SolidBrush ([System.Drawing.Color]::FromArgb(255, 190, 205, 225))
    $title = "VPN Key"; $sub = "for Windscribe."

    # Centre the glyph + text group horizontally: measure the text (typographic, no padding)
    # so the layout stays centred if the copy or font changes.
    $fmt = [System.Drawing.StringFormat]::GenericTypographic
    $rad = 36; $stroke = 9; $gap = 18
    $glyphW = $rad * 2 + $stroke
    $textW = [Math]::Max($g.MeasureString($title, $f1, 1000, $fmt).Width, $g.MeasureString($sub, $f2, 1000, $fmt).Width)
    $groupW = $glyphW + $gap + $textW
    $left = [int](($bmp.Width - $groupW) / 2)

    $cx = $left + [int]($glyphW / 2)
    Draw-Power $g $cx 90 $rad $stroke

    $tx = $left + $glyphW + $gap
    $g.DrawString($title, $f1, $white, $tx, 60, $fmt)
    $g.DrawString($sub, $f2, $grey, ($tx + 2), 100, $fmt)
    $g.Dispose()
    $bmp.Save($path, [System.Drawing.Imaging.ImageFormat]::Png)
    $bmp.Dispose()
}

function New-Icon([string]$path) {
    $bmp = New-Object System.Drawing.Bitmap 192, 192
    $g = [System.Drawing.Graphics]::FromImage($bmp)
    $g.SmoothingMode = "AntiAlias"
    $g.Clear([System.Drawing.Color]::Transparent)
    $rect = New-Object System.Drawing.Rectangle 4, 4, 184, 184
    $bg = New-Object System.Drawing.Drawing2D.LinearGradientBrush $rect, $navy1, $navy2, 60
    $g.FillEllipse($bg, $rect)
    Draw-Power $g 96 99 54 14
    $g.Dispose()
    $bmp.Save($path, [System.Drawing.Imaging.ImageFormat]::Png)
    $bmp.Dispose()
}

New-Banner (Join-Path $out "banner_key.png")
New-Icon (Join-Path $out "ic_launcher.png")
Write-Host "art written to $out"
