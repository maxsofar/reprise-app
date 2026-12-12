using System.Runtime.InteropServices;

namespace Reprise.Core;

/// <summary>A plain child window inside the app's window for mpv to draw into (mpv --wid).</summary>
public sealed class PlayerSurface : IDisposable
{
    public IntPtr Handle { get; private set; }

    [DllImport("user32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern IntPtr CreateWindowExW(int exStyle, string cls, string? name, int style, int x, int y, int w, int h, IntPtr parent, IntPtr menu, IntPtr inst, IntPtr param);
    [DllImport("user32.dll")] private static extern bool SetWindowPos(IntPtr h, IntPtr after, int x, int y, int w, int cx, uint flags);
    [DllImport("user32.dll")] private static extern bool DestroyWindow(IntPtr h);
    [DllImport("user32.dll")] private static extern bool ShowWindow(IntPtr h, int cmd);

    private const int WsChild = 0x40000000, WsVisible = 0x10000000, WsClipSiblings = 0x04000000, WsClipChildren = 0x02000000, SsBlackRect = 0x4;

    public PlayerSurface(IntPtr parent)
    {
        Handle = CreateWindowExW(0, "STATIC", null, WsChild | WsVisible | WsClipSiblings | WsClipChildren | SsBlackRect, 0, 0, 100, 100, parent, IntPtr.Zero, IntPtr.Zero, IntPtr.Zero);
        if (Handle == IntPtr.Zero) throw new InvalidOperationException("Couldn't make the video area.");
    }

    public void Place(int x, int y, int w, int h) => SetWindowPos(Handle, IntPtr.Zero, x, y, Math.Max(w, 1), Math.Max(h, 1), 0x0040 /* SWP_SHOWWINDOW */);
    public void Show(bool visible) => ShowWindow(Handle, visible ? 5 : 0);

    public void Dispose()
    {
        if (Handle != IntPtr.Zero) DestroyWindow(Handle);
        Handle = IntPtr.Zero;
    }
}
