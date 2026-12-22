import { useEffect } from "react";
import { Avatar } from "./components/ui";
import { AuthPage, Logo } from "./pages/AuthPage";
import { HomePage } from "./pages/HomePage";
import { JoinPage } from "./pages/JoinPage";
import { SquadPage } from "./pages/SquadPage";
import { match, navigate, usePath } from "./router";
import { signOut, useSession } from "./session";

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
    const squad = match("/squads/:id", pathname);
    document.title = squad ? "Squad · SquadUp" : pathname.startsWith("/join") ? "Join a squad · SquadUp" : "SquadUp";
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
      <header className="topbar">
        <div className="topbar-inner">
          <Logo />
          <div className="topbar-user">
            <Avatar name={me.displayName} id={me.userId} size={30} />
            <span className="topbar-name">{me.displayName}</span>
            <button className="button button-quiet button-small" onClick={signOut}>
              Sign out
            </button>
          </div>
        </div>
      </header>
      {page}
    </>
  );
}

function NotFound() {
  return (
    <main className="page narrow">
      <section className="card empty">
        <h1>Nothing here</h1>
        <p className="muted">That page doesn't exist.</p>
        <button className="button" onClick={() => navigate("/")}>
          Go to your squads
        </button>
      </section>
    </main>
  );
}
