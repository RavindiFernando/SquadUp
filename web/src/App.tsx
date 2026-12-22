import { useEffect } from "react";
import { AuthPage } from "./pages/AuthPage";
import { HomePage } from "./pages/HomePage";
import { JoinPage } from "./pages/JoinPage";
import { SquadPage } from "./pages/SquadPage";
import { linkProps, match, navigate, usePath } from "./router";
import { signOut, useSession } from "./session";
import { Avatar, LogoMark } from "./components/ui";

export function App() {
  const path = usePath();
  const me = useSession();
  const pathname = path.split("?")[0];
  const publicPage = pathname === "/signin" || pathname === "/signup";

  // Signed-out visitors go to sign-in and come back to where they were heading (an invite link, say).
  useEffect(() => {
    if (!me && !publicPage) navigate(`/signin?next=${encodeURIComponent(path)}`, { replace: true });
    if (me && publicPage) navigate("/", { replace: true });
  }, [me, publicPage, path]);

  useEffect(() => {
    document.title = match("/squads/:id", pathname)
      ? "Squad · SquadUp"
      : pathname.startsWith("/join")
        ? "Join a squad · SquadUp"
        : "SquadUp";
  }, [pathname]);

  if (!me) {
    return publicPage ? <AuthPage mode={pathname === "/signup" ? "signup" : "signin"} /> : null;
  }
  if (publicPage) return null;

  let page;
  let params: Record<string, string> | null;
  if (pathname === "/") page = <HomePage />;
  else if ((params = match("/squads/:id", pathname))) page = <SquadPage key={params.id} id={params.id} />;
  else if ((params = match("/join/:token", pathname))) page = <JoinPage token={params.token} />;
  else page = <NotFound />;

  return (
    <>
      <header className="masthead">
        <div className="masthead-inner">
          <Wordmark />
          <nav className="masthead-user">
            <span className="masthead-me">
              <Avatar name={me.displayName} id={me.userId} size="sm" />
              <span>{me.displayName}</span>
            </span>
            <button className="button button-small" onClick={signOut}>
              Sign out
            </button>
          </nav>
        </div>
      </header>
      {page}
    </>
  );
}

export function Wordmark() {
  return (
    <a className="wordmark" {...linkProps("/")}>
      <LogoMark />
      <span>SquadUp</span>
    </a>
  );
}

function NotFound() {
  return (
    <main className="page page-narrow">
      <div className="card empty">
        <h1>Nothing here</h1>
        <p className="muted">That page doesn't exist.</p>
        <button className="button" onClick={() => navigate("/")}>
          Back to your squads
        </button>
      </div>
    </main>
  );
}
