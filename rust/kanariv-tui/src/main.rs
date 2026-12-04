fn main() -> std::process::ExitCode {
    if let Err(err) = kanariv_tui::run(kanariv_tui::LaunchOptions::default()) {
        eprintln!("kanariv-tui: {err}");
        return std::process::ExitCode::FAILURE;
    }
    std::process::ExitCode::SUCCESS
}
