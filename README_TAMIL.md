# Tailscale Chat + Remote File Server

இது இரண்டு Android போன்களுக்கான ஆரம்பகட்ட development source.

## Build
Android Studio + Android SDK உள்ள கணினியில் project-ஐத் திறந்து `gradle assembleDebug` இயக்கவும். GitHub Actions workflow மூலமும் Debug APK build செய்யலாம்.

## இணைப்பு
1. இரண்டு போன்களிலும் Tailscale நிறுவி ஒரே tailnet-இல் இணைக்கவும்.
2. இரண்டு போன்களிலும் இந்த app-ஐ நிறுவி Start my server அழுத்தவும்.
3. எதிர் போனின் Tailscale IPv4 முகவரி மற்றும் `8765` port பயன்படுத்தி இணைக்கவும்.

## முக்கிய வரம்புகள்
இது இன்னும் முழுமையான APK அல்ல. Server token-ஐ app-ல் காட்டும் pairing UI, SAF மூலம் பயனர் தேர்வு செய்யும் shared folder, உண்மையான local file download/upload UI, rename/move/delete கட்டுப்பாடுகள் மற்றும் பாதுகாப்பு மேம்பாடுகள் இன்னும் தேவை. இப்போது server app-specific Shared folder-ஐ மட்டுமே பயன்படுத்துகிறது. இரண்டு உண்மையான போன்களில் சோதனை செய்யப்படவில்லை. HTTP end-to-end encryption அல்ல; நம்பகமான Tailscale tailnet-க்குள் மட்டும் பயன்படுத்தவும்; public internet-க்கு port-ஐ திறக்க வேண்டாம்.
