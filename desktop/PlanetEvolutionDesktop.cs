using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Net;
using System.Net.Http;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading.Tasks;
using System.Windows.Forms;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.WinForms;

namespace PlanetEvolutionDesktop
{
    internal static class NativeMethods
    {
        public const int DWMWA_USE_IMMERSIVE_DARK_MODE_BEFORE_20H1 = 19;
        public const int DWMWA_USE_IMMERSIVE_DARK_MODE = 20;
        public const int JobObjectExtendedLimitInformation = 9;
        public const uint JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE = 0x2000;
        public const uint VK_F11 = 0x7A;

        [DllImport("user32.dll", SetLastError = true)]
        public static extern bool SetProcessDpiAwarenessContext(IntPtr dpiContext);

        [DllImport("user32.dll", SetLastError = true)]
        public static extern bool SetProcessDPIAware();

        [DllImport("dwmapi.dll", PreserveSig = true)]
        public static extern int DwmSetWindowAttribute(IntPtr hwnd, int attr, ref int attrValue, int attrSize);

        [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
        public static extern IntPtr CreateJobObject(IntPtr lpJobAttributes, string lpName);

        [DllImport("kernel32.dll", SetLastError = true)]
        public static extern bool SetInformationJobObject(IntPtr hJob, int infoType, IntPtr lpJobObjectInfo, uint cbJobObjectInfoLength);

        [DllImport("kernel32.dll", SetLastError = true)]
        public static extern bool AssignProcessToJobObject(IntPtr hJob, IntPtr hProcess);

        [DllImport("kernel32.dll", SetLastError = true)]
        public static extern bool CloseHandle(IntPtr hObject);

        [StructLayout(LayoutKind.Sequential)]
        public struct IO_COUNTERS
        {
            public ulong ReadOperationCount;
            public ulong WriteOperationCount;
            public ulong OtherOperationCount;
            public ulong ReadTransferCount;
            public ulong WriteTransferCount;
            public ulong OtherTransferCount;
        }

        [StructLayout(LayoutKind.Sequential)]
        public struct JOBOBJECT_BASIC_LIMIT_INFORMATION
        {
            public long PerProcessUserTimeLimit;
            public long PerJobUserTimeLimit;
            public uint LimitFlags;
            public UIntPtr MinimumWorkingSetSize;
            public UIntPtr MaximumWorkingSetSize;
            public uint ActiveProcessLimit;
            public UIntPtr Affinity;
            public uint PriorityClass;
            public uint SchedulingClass;
        }

        [StructLayout(LayoutKind.Sequential)]
        public struct JOBOBJECT_EXTENDED_LIMIT_INFORMATION
        {
            public JOBOBJECT_BASIC_LIMIT_INFORMATION BasicLimitInformation;
            public IO_COUNTERS IoInfo;
            public UIntPtr ProcessMemoryLimit;
            public UIntPtr JobMemoryLimit;
            public UIntPtr PeakProcessMemoryUsed;
            public UIntPtr PeakJobMemoryUsed;
        }
    }

    internal sealed class ChildProcessJob : IDisposable
    {
        private IntPtr _handle;

        public ChildProcessJob()
        {
            _handle = NativeMethods.CreateJobObject(IntPtr.Zero, null);
            if (_handle == IntPtr.Zero)
            {
                return;
            }

            NativeMethods.JOBOBJECT_EXTENDED_LIMIT_INFORMATION info = new NativeMethods.JOBOBJECT_EXTENDED_LIMIT_INFORMATION();
            info.BasicLimitInformation.LimitFlags = NativeMethods.JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE;

            int length = Marshal.SizeOf(typeof(NativeMethods.JOBOBJECT_EXTENDED_LIMIT_INFORMATION));
            IntPtr ptr = Marshal.AllocHGlobal(length);
            try
            {
                Marshal.StructureToPtr(info, ptr, false);
                NativeMethods.SetInformationJobObject(_handle, NativeMethods.JobObjectExtendedLimitInformation, ptr, (uint)length);
            }
            finally
            {
                Marshal.FreeHGlobal(ptr);
            }
        }

        public void AddProcess(Process process)
        {
            if (_handle == IntPtr.Zero || process == null)
            {
                return;
            }
            try
            {
                NativeMethods.AssignProcessToJobObject(_handle, process.Handle);
            }
            catch
            {
            }
        }

        public void Dispose()
        {
            if (_handle != IntPtr.Zero)
            {
                NativeMethods.CloseHandle(_handle);
                _handle = IntPtr.Zero;
            }
        }
    }

    internal sealed class MainForm : Form
    {
        private readonly bool _isDebug;
        private readonly string _baseDir;
        private readonly string _logPath;
        private readonly object _logLock = new object();
        private readonly Queue<string> _recentLogs = new Queue<string>();
        private StreamWriter _logWriter;

        private readonly ChildProcessJob _job = new ChildProcessJob();
        private Process _backendProcess;
        private int _port;
        private string _serverUrl;

        private WebView2 _webView;
        private bool _isFullscreen;
        private FormBorderStyle _prevBorderStyle;
        private FormWindowState _prevWindowState;
        private Rectangle _prevBounds;
        private bool _closing;

        public MainForm(bool isDebug)
        {
            _isDebug = isDebug;
            _baseDir = AppDomain.CurrentDomain.BaseDirectory;
            _logPath = Path.Combine(_baseDir, "logs", "desktop-backend.log");

            this.Text = "星球演化 · Planet Evolution";
            this.BackColor = Color.FromArgb(11, 16, 29);
            this.StartPosition = FormStartPosition.CenterScreen;
            this.MinimumSize = new Size(1024, 680);
            this.KeyPreview = true;

            Rectangle workArea = Screen.PrimaryScreen.WorkingArea;
            int width = Math.Min(1440, workArea.Width - 40);
            int height = Math.Min(900, workArea.Height - 40);
            if (width < 1024) width = Math.Min(1024, workArea.Width);
            if (height < 680) height = Math.Min(680, workArea.Height);
            this.ClientSize = new Size(width, height);

            try
            {
                Icon appIcon = Icon.ExtractAssociatedIcon(Application.ExecutablePath);
                if (appIcon != null)
                {
                    this.Icon = appIcon;
                }
            }
            catch
            {
            }

            _webView = new WebView2();
            _webView.Dock = DockStyle.Fill;
            _webView.DefaultBackgroundColor = Color.FromArgb(11, 16, 29);
            this.Controls.Add(_webView);

            this.HandleCreated += OnFormHandleCreated;
            this.Load += OnFormLoad;
            this.KeyDown += OnFormKeyDown;
            this.FormClosing += OnFormClosing;
        }

        private void OnFormHandleCreated(object sender, EventArgs e)
        {
            try
            {
                int useDark = 1;
                int hr = NativeMethods.DwmSetWindowAttribute(this.Handle, NativeMethods.DWMWA_USE_IMMERSIVE_DARK_MODE, ref useDark, 4);
                if (hr != 0)
                {
                    NativeMethods.DwmSetWindowAttribute(this.Handle, NativeMethods.DWMWA_USE_IMMERSIVE_DARK_MODE_BEFORE_20H1, ref useDark, 4);
                }
            }
            catch
            {
            }
        }

        private void OnFormKeyDown(object sender, KeyEventArgs e)
        {
            if (e.KeyCode == Keys.F11)
            {
                ToggleFullscreen();
                e.Handled = true;
            }
        }

        private void ToggleFullscreen()
        {
            if (!_isFullscreen)
            {
                _prevBorderStyle = this.FormBorderStyle;
                _prevWindowState = this.WindowState;
                _prevBounds = this.Bounds;
                this.FormBorderStyle = FormBorderStyle.None;
                this.WindowState = FormWindowState.Maximized;
                _isFullscreen = true;
            }
            else
            {
                this.WindowState = _prevWindowState;
                this.FormBorderStyle = _prevBorderStyle;
                if (_prevWindowState == FormWindowState.Normal)
                {
                    this.Bounds = _prevBounds;
                }
                _isFullscreen = false;
            }
        }

        private async void OnFormLoad(object sender, EventArgs e)
        {
            if (!EnsureWebView2Runtime())
            {
                this.Close();
                return;
            }

            try
            {
                string userDataDir = Path.Combine(
                    Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
                    "PlanetEvolution",
                    "WebView2");
                Directory.CreateDirectory(userDataDir);

                CoreWebView2Environment env = await CoreWebView2Environment.CreateAsync(null, userDataDir, null);
                await _webView.EnsureCoreWebView2Async(env);

                CoreWebView2Settings settings = _webView.CoreWebView2.Settings;
                settings.AreDefaultContextMenusEnabled = _isDebug;
                settings.AreDevToolsEnabled = _isDebug;
                settings.IsStatusBarEnabled = false;
                settings.AreBrowserAcceleratorKeysEnabled = true;
                settings.IsZoomControlEnabled = true;

                _webView.CoreWebView2.NewWindowRequested += OnNewWindowRequested;
                _webView.CoreWebView2.ContainsFullScreenElementChanged += OnContainsFullScreenElementChanged;
                _webView.KeyDown += OnFormKeyDown;

                _webView.CoreWebView2.NavigateToString(BuildSplashHtml());
            }
            catch (Exception ex)
            {
                MessageBox.Show(
                    string.Format("初始化 WebView2 界面组件失败：\n{0}", ex.Message),
                    "星球演化 - 启动失败",
                    MessageBoxButtons.OK,
                    MessageBoxIcon.Error);
                this.Close();
                return;
            }

            try
            {
                _port = GetFreeTcpPort();
                _serverUrl = string.Format("http://127.0.0.1:{0}/", _port);
                StartBackend(_port);
            }
            catch (Exception ex)
            {
                ShowErrorPage("后端引擎启动异常", ex.Message);
                return;
            }

            bool ready = await WaitForBackendAsync(45000);
            if (_closing)
            {
                return;
            }

            if (ready)
            {
                _webView.CoreWebView2.Navigate(_serverUrl);
            }
            else
            {
                string title = (_backendProcess != null && _backendProcess.HasExited)
                    ? string.Format("后端引擎已意外退出（退出码 {0}）", _backendProcess.ExitCode)
                    : "后端引擎启动超时";
                ShowErrorPage(title, GetRecentLogsText());
            }
        }

        private bool EnsureWebView2Runtime()
        {
            try
            {
                string version = CoreWebView2Environment.GetAvailableBrowserVersionString();
                if (!string.IsNullOrEmpty(version))
                {
                    return true;
                }
            }
            catch
            {
            }

            DialogResult result = MessageBox.Show(
                "当前系统未检测到 Microsoft Edge WebView2 Runtime。\n\n是否打开微软官方下载页面进行安装？",
                "星球演化 - 缺少运行组件",
                MessageBoxButtons.YesNo,
                MessageBoxIcon.Warning);

            if (result == DialogResult.Yes)
            {
                try
                {
                    Process.Start(new ProcessStartInfo("https://go.microsoft.com/fwlink/p/?LinkId=2124703") { UseShellExecute = true });
                }
                catch
                {
                }
            }
            return false;
        }

        private void OnNewWindowRequested(object sender, CoreWebView2NewWindowRequestedEventArgs e)
        {
            e.Handled = true;
            if (string.IsNullOrEmpty(e.Uri))
            {
                return;
            }

            if (!string.IsNullOrEmpty(_serverUrl) && e.Uri.StartsWith(_serverUrl, StringComparison.OrdinalIgnoreCase))
            {
                _webView.CoreWebView2.Navigate(e.Uri);
                return;
            }

            try
            {
                Process.Start(new ProcessStartInfo(e.Uri) { UseShellExecute = true });
            }
            catch
            {
            }
        }

        private void OnContainsFullScreenElementChanged(object sender, object e)
        {
            if (_webView != null && _webView.CoreWebView2 != null)
            {
                bool wantFull = _webView.CoreWebView2.ContainsFullScreenElement;
                if (wantFull != _isFullscreen)
                {
                    ToggleFullscreen();
                }
            }
        }

        private static int GetFreeTcpPort()
        {
            TcpListener listener = new TcpListener(IPAddress.Loopback, 0);
            try
            {
                listener.Start();
                return ((IPEndPoint)listener.LocalEndpoint).Port;
            }
            finally
            {
                listener.Stop();
            }
        }

        private void OpenLogFile()
        {
            try
            {
                string logDir = Path.GetDirectoryName(_logPath);
                if (!string.IsNullOrEmpty(logDir))
                {
                    Directory.CreateDirectory(logDir);
                }
                _logWriter = new StreamWriter(_logPath, false, new UTF8Encoding(false));
                _logWriter.AutoFlush = true;
            }
            catch
            {
                _logWriter = null;
            }
        }

        private void AppendLog(string line)
        {
            if (line == null)
            {
                return;
            }
            lock (_logLock)
            {
                _recentLogs.Enqueue(line);
                while (_recentLogs.Count > 120)
                {
                    _recentLogs.Dequeue();
                }
                if (_logWriter != null)
                {
                    try
                    {
                        _logWriter.WriteLine(line);
                    }
                    catch
                    {
                    }
                }
            }
        }

        private string GetRecentLogsText()
        {
            lock (_logLock)
            {
                if (_recentLogs.Count == 0)
                {
                    return "（暂无日志输出）";
                }
                StringBuilder sb = new StringBuilder();
                foreach (string line in _recentLogs)
                {
                    sb.AppendLine(line);
                }
                return sb.ToString();
            }
        }

        private void StartBackend(int port)
        {
            OpenLogFile();

            string bundledJavaw = Path.Combine(_baseDir, "runtime", "bin", "javaw.exe");
            string javaExe = File.Exists(bundledJavaw) ? bundledJavaw : "javaw.exe";

            string jarPath = Path.Combine(_baseDir, "app", "planet-evolution.jar");
            if (!File.Exists(jarPath))
            {
                throw new FileNotFoundException("未找到应用核心包：" + jarPath);
            }

            string classpath = "app\\planet-evolution.jar;app\\lib\\*";
            string args = string.Format(
                "-Dfile.encoding=UTF-8 --enable-native-access=ALL-UNNAMED -Xms128m -Xmx1024m -cp \"{0}\" com.planet.evolution.PlanetEvolutionApplication --server.port={1} --server.address=127.0.0.1",
                classpath,
                port);

            AppendLog(string.Format("[Desktop] Starting backend: {0} {1}", javaExe, args));

            ProcessStartInfo psi = new ProcessStartInfo();
            psi.FileName = javaExe;
            psi.Arguments = args;
            psi.WorkingDirectory = _baseDir;
            psi.UseShellExecute = false;
            psi.CreateNoWindow = true;
            psi.RedirectStandardOutput = true;
            psi.RedirectStandardError = true;
            psi.StandardOutputEncoding = Encoding.UTF8;
            psi.StandardErrorEncoding = Encoding.UTF8;

            _backendProcess = new Process();
            _backendProcess.StartInfo = psi;
            _backendProcess.EnableRaisingEvents = true;
            _backendProcess.OutputDataReceived += delegate(object s, DataReceivedEventArgs ev)
            {
                if (ev.Data != null)
                {
                    AppendLog(ev.Data);
                }
            };
            _backendProcess.ErrorDataReceived += delegate(object s, DataReceivedEventArgs ev)
            {
                if (ev.Data != null)
                {
                    AppendLog("[ERR] " + ev.Data);
                }
            };

            if (!_backendProcess.Start())
            {
                throw new InvalidOperationException("无法启动 Java 后端进程。");
            }

            _job.AddProcess(_backendProcess);
            _backendProcess.BeginOutputReadLine();
            _backendProcess.BeginErrorReadLine();
        }

        private async Task<bool> WaitForBackendAsync(int timeoutMs)
        {
            string probeUrl = _serverUrl + "api/world";
            Stopwatch sw = Stopwatch.StartNew();

            using (HttpClient client = new HttpClient())
            {
                client.Timeout = TimeSpan.FromMilliseconds(1500);
                while (!_closing && sw.ElapsedMilliseconds < timeoutMs)
                {
                    if (_backendProcess == null || _backendProcess.HasExited)
                    {
                        await Task.Delay(150);
                        return false;
                    }

                    try
                    {
                        HttpResponseMessage resp = await client.GetAsync(probeUrl);
                        if ((int)resp.StatusCode >= 200 && (int)resp.StatusCode < 300)
                        {
                            AppendLog(string.Format("[Desktop] Backend ready in {0} ms on port {1}", sw.ElapsedMilliseconds, _port));
                            return true;
                        }
                    }
                    catch
                    {
                    }

                    await Task.Delay(200);
                }
            }

            return false;
        }

        private void ShowErrorPage(string title, string detail)
        {
            if (_webView == null || _webView.CoreWebView2 == null)
            {
                MessageBox.Show(title + "\n\n" + detail, "星球演化 - 启动失败", MessageBoxButtons.OK, MessageBoxIcon.Error);
                return;
            }

            string safeTitle = WebUtility.HtmlEncode(title);
            string safeDetail = WebUtility.HtmlEncode(detail);
            string safeLogPath = WebUtility.HtmlEncode(_logPath);

            string html =
                "<!DOCTYPE html><html lang='zh-CN'><head><meta charset='UTF-8'><style>" +
                "body{margin:0;background:#0b101d;color:#e7ecf5;font-family:'Microsoft YaHei UI','Segoe UI',sans-serif;padding:40px;box-sizing:border-box;}" +
                ".card{max-width:860px;margin:40px auto;background:#131b2e;border:1px solid rgba(212,175,55,.45);border-radius:12px;padding:28px;box-shadow:0 16px 48px rgba(0,0,0,.5);}" +
                "h1{margin:0 0 10px;color:#f3cf68;font-size:22px;}" +
                "p{margin:0 0 16px;color:#a9b4c8;font-size:13px;line-height:1.6;}" +
                "pre{background:#090d16;border:1px solid #26324d;border-radius:8px;padding:14px;color:#cfd9ea;font-family:Consolas,monospace;font-size:12px;max-height:380px;overflow:auto;white-space:pre-wrap;word-break:break-word;}" +
                "</style></head><body><div class='card'>" +
                "<h1>" + safeTitle + "</h1>" +
                "<p>日志文件：" + safeLogPath + "</p>" +
                "<pre>" + safeDetail + "</pre>" +
                "</div></body></html>";

            _webView.CoreWebView2.NavigateToString(html);
        }

        private static string BuildSplashHtml()
        {
            return
                "<!DOCTYPE html><html lang='zh-CN'><head><meta charset='UTF-8'><style>" +
                "*{box-sizing:border-box;user-select:none;}" +
                "body{margin:0;height:100vh;display:flex;align-items:center;justify-content:center;overflow:hidden;" +
                "background:radial-gradient(circle at 50% 42%,#1a2744 0%,#0d1424 55%,#070b14 100%);" +
                "color:#f3e5bc;font-family:'Microsoft YaHei UI','Segoe UI',sans-serif;}" +
                ".wrap{text-align:center;}" +
                ".emblem{position:relative;width:132px;height:132px;margin:0 auto 28px;}" +
                ".planet{position:absolute;inset:26px;border-radius:50%;" +
                "background:radial-gradient(circle at 35% 32%,#4f8bc9 0%,#1f4678 52%,#0c1f3d 100%);" +
                "box-shadow:0 0 36px rgba(79,139,201,.38),inset -10px -12px 24px rgba(0,0,0,.6);}" +
                ".orbit{position:absolute;inset:0;border-radius:50%;border:2px solid rgba(212,175,55,.22);" +
                "border-top-color:#f0c954;border-right-color:rgba(240,201,84,.65);animation:spin 2.2s linear infinite;}" +
                ".orbit2{position:absolute;inset:12px;border-radius:50%;border:1.5px solid rgba(114,179,255,.18);" +
                "border-bottom-color:#6fb8ff;animation:spin-rev 3.4s linear infinite;}" +
                "h1{margin:0;font-size:32px;letter-spacing:4px;font-weight:600;color:#f5d576;text-shadow:0 2px 18px rgba(245,213,118,.28);}" +
                ".sub{margin:8px 0 26px;font-size:12px;letter-spacing:5px;color:#8fa3c4;text-transform:uppercase;}" +
                ".status{font-size:14px;color:#d6deee;letter-spacing:1px;}" +
                ".dots::after{content:'';animation:dots 1.5s steps(4,end) infinite;}" +
                ".tip{margin-top:24px;font-size:12px;color:#667896;}" +
                "@keyframes spin{to{transform:rotate(360deg);}}" +
                "@keyframes spin-rev{to{transform:rotate(-360deg);}}" +
                "@keyframes dots{0%{content:'';}25%{content:'.';}50%{content:'..';}75%{content:'...';}100%{content:'';}}" +
                "</style></head><body><div class='wrap'>" +
                "<div class='emblem'><div class='orbit'></div><div class='orbit2'></div><div class='planet'></div></div>" +
                "<h1>星球演化</h1>" +
                "<div class='sub'>Planet Evolution</div>" +
                "<div class='status'>正在启动演化引擎<span class='dots'></span></div>" +
                "<div class='tip'>按 F11 可切换全屏模式</div>" +
                "</div></body></html>";
        }

        private void StopBackend()
        {
            if (_backendProcess != null)
            {
                try
                {
                    if (!_backendProcess.HasExited && _port > 0)
                    {
                        TrySaveBeforeExit();
                    }
                }
                catch
                {
                }
                try
                {
                    if (!_backendProcess.HasExited)
                    {
                        _backendProcess.Kill();
                        _backendProcess.WaitForExit(2000);
                    }
                }
                catch
                {
                }
                finally
                {
                    try
                    {
                        _backendProcess.Dispose();
                    }
                    catch
                    {
                    }
                    _backendProcess = null;
                }
            }

            lock (_logLock)
            {
                if (_logWriter != null)
                {
                    try
                    {
                        _logWriter.Flush();
                        _logWriter.Dispose();
                    }
                    catch
                    {
                    }
                    _logWriter = null;
                }
            }
        }

        private void TrySaveBeforeExit()
        {
            try
            {
                HttpWebRequest req = (HttpWebRequest)WebRequest.Create("http://127.0.0.1:" + _port + "/api/world/save");
                req.Method = "POST";
                req.Timeout = 2000;
                req.ReadWriteTimeout = 2000;
                req.ContentLength = 0;
                using (HttpWebResponse resp = (HttpWebResponse)req.GetResponse())
                {
                    resp.Close();
                }
                AppendLog("退出前已自动调用 /api/world/save 落盘。");
            }
            catch (Exception ex)
            {
                AppendLog("退出前自动存档跳过：" + ex.Message);
            }
        }

        private void OnFormClosing(object sender, FormClosingEventArgs e)
        {
            _closing = true;
            StopBackend();
            _job.Dispose();
            if (_webView != null)
            {
                try
                {
                    _webView.Dispose();
                }
                catch
                {
                }
                _webView = null;
            }
        }
    }

    internal static class Program
    {
        [STAThread]
        private static void Main(string[] args)
        {
            bool isDebug = false;
            if (args != null)
            {
                for (int i = 0; i < args.Length; i++)
                {
                    if (string.Equals(args[i], "--debug", StringComparison.OrdinalIgnoreCase))
                    {
                        isDebug = true;
                    }
                }
            }

            try
            {
                // PER_MONITOR_AWARE_V2 = -4
                NativeMethods.SetProcessDpiAwarenessContext(new IntPtr(-4));
            }
            catch
            {
                try
                {
                    NativeMethods.SetProcessDPIAware();
                }
                catch
                {
                }
            }

            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);
            Application.Run(new MainForm(isDebug));
        }
    }
}
