import SwiftUI

/// Sign in, or create a rider account when the admin has sign-up open.
/// M01–M03: leading-aligned mark + DOGASUR lockup, segmented mode, inline correction
/// (no shake). The form keeps what was typed when a submit fails.
struct AuthScreen: View {
    let signupsOpen: Bool
    let busy: Bool
    let error: String?
    let onSignIn: (String, String) -> Void
    let onSignUp: (NewAccountInput) -> Void
    let onClearError: () -> Void

    enum AuthMode: String {
        case signIn
        case signUp
    }

    enum FieldKey {
        case name, id, password
    }

    @State private var mode: AuthMode = .signIn
    @State private var name = ""
    @State private var id = ""
    @State private var password = ""
    @State private var formError: (field: FieldKey, message: String)?
    @State private var appeared = false
    @FocusState private var focus: FieldKey?

    private static func isValidId(_ handle: String) -> Bool {
        handle.range(of: "^[a-z0-9_]{3,32}$", options: .regularExpression) != nil
    }

    private var creating: Bool {
        signupsOpen && mode == .signUp
    }

    private var shownError: String? {
        formError?.message ?? error
    }

    /// Same rules and wording as the API, so the form can answer before a round trip.
    private func formProblem() -> (field: FieldKey, message: String)? {
        let handle = id.trimmingCharacters(in: .whitespaces).lowercased()
        if creating && name.trimmingCharacters(in: .whitespaces).isEmpty {
            return (.name, "Enter your name.")
        }
        if creating && name.trimmingCharacters(in: .whitespaces).components(separatedBy: .whitespaces).filter { !$0.isEmpty }.joined(separator: " ").count > 40 {
            return (.name, "Use a shorter name.")
        }
        if handle.isEmpty {
            return (.id, "Enter your id.")
        }
        if creating && !AuthScreen.isValidId(handle) {
            return (.id, "Use 3 to 32 letters, numbers, or underscores for the id.")
        }
        if password.isEmpty {
            return (.password, "Enter your password.")
        }
        if creating && (password.count < 8 || password.count > 64) {
            return (.password, "Use 8 to 64 characters for the password.")
        }
        return nil
    }

    private func submit() {
        guard !busy else { return }
        if let problem = formProblem() {
            onClearError()
            formError = problem
            focus = problem.field
            return
        }
        formError = nil
        focus = nil
        if creating {
            onSignUp(NewAccountInput(id: id.trimmingCharacters(in: .whitespaces), name: name, password: password))
        } else {
            onSignIn(id.trimmingCharacters(in: .whitespaces), password)
        }
    }

    private func edit(_ setter: @escaping (String) -> Void) -> (String) -> Void {
        { value in
            setter(value)
            if formError != nil { formError = nil }
            if error != nil { onClearError() }
        }
    }

    var body: some View {
        ScrollView {
            VStack(spacing: 0) {
                // Leading-aligned lockup: mark + DOGASUR wordmark (M01 registers once).
                HStack(spacing: Theme.spacing.md) {
                    BrandMark(size: creating ? 64 : 96, glow: true)
                        .animation(Motion.inPlace(), value: creating)
                    VStack(alignment: .leading, spacing: Theme.spacing.xs) {
                        Text("Dogasur")
                            .font(.system(size: Theme.typography.display, weight: .bold))
                            .tracking(-0.8)
                            .foregroundStyle(Theme.colors.textPrimary)
                            .accessibilityAddTraits(.isHeader)
                        if !creating {
                            Text("Find one nearby. Ride in seconds.")
                                .font(.system(size: Theme.typography.body))
                                .foregroundStyle(Theme.colors.textSecondary)
                        }
                        StatusPill(label: "v\(AppConfig.clientVersion) · Stable")
                    }
                    Spacer(minLength: 0)
                }
                .padding(.horizontal, Theme.spacing.lg)
                .padding(.vertical, Theme.spacing.xl)
                .opacity(appeared ? 1 : 0)
                .scaleEffect(appeared ? 1 : 0.94, anchor: .leading)

                VStack(spacing: Theme.spacing.lg) {
                    if signupsOpen {
                        SegmentedControl(
                            segments: [
                                Segment(key: AuthMode.signIn.rawValue, label: "Sign in"),
                                Segment(key: AuthMode.signUp.rawValue, label: "Create account"),
                            ],
                            value: Binding(
                                get: { mode.rawValue },
                                set: { next in
                                    guard !busy, let nextMode = AuthMode(rawValue: next), nextMode != mode else { return }
                                    formError = nil
                                    onClearError()
                                    mode = nextMode
                                }
                            ),
                            disabled: busy
                        )
                    } else {
                        Text("New accounts are closed. Ask your admin for a rider ID.")
                            .font(.system(size: Theme.typography.label))
                            .foregroundStyle(Theme.colors.textSecondary)
                            .frame(maxWidth: .infinity, alignment: .leading)
                    }

                    VStack(alignment: .leading, spacing: Theme.spacing.xs) {
                        Text(creating ? "Create your account" : "Welcome back")
                            .font(.system(size: Theme.typography.title, weight: .bold))
                            .tracking(-0.5)
                            .foregroundStyle(Theme.colors.textPrimary)
                        Text(creating
                            ? "Your name is what the admin sees. Your rider ID is what you sign in with."
                            : "Sign in with your rider ID and password.")
                            .font(.system(size: Theme.typography.body))
                            .foregroundStyle(Theme.colors.textSecondary)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)

                    VStack(spacing: Theme.spacing.md) {
                        if creating {
                            LabeledField(
                                label: "Name",
                                value: Binding(get: { name }, set: edit { name = $0 }),
                                helper: nil,
                                invalid: formError?.field == .name,
                                editable: !busy,
                                contentType: .name,
                                submitLabel: .next,
                                autocapitalization: .words,
                                onSubmit: { focus = .id }
                            )
                            .focused($focus, equals: .name)
                            .transition(.opacity.combined(with: .offset(y: 8)))
                        }
                        LabeledField(
                            label: "Rider ID",
                            value: Binding(get: { id }, set: edit { id = $0 }),
                            helper: creating ? "3–32 letters, numbers, or underscores." : nil,
                            invalid: formError?.field == .id,
                            editable: !busy,
                            contentType: .username,
                            submitLabel: .next,
                            onSubmit: { focus = .password }
                        )
                        .focused($focus, equals: .id)
                        LabeledField(
                            label: "Password",
                            value: Binding(get: { password }, set: edit { password = $0 }),
                            secure: true,
                            helper: creating ? "8–64 characters." : nil,
                            invalid: formError?.field == .password,
                            editable: !busy,
                            contentType: creating ? .newPassword : .password,
                            submitLabel: .go,
                            onSubmit: submit
                        )
                        .focused($focus, equals: .password)
                    }

                    VStack(spacing: Theme.spacing.ms) {
                        if let shownError {
                            NoticeView(tone: .problem, text: shownError)
                        }
                        AppButton(
                            label: creating ? "Create account" : "Sign in",
                            icon: creating ? "person.badge.plus" : "arrow.right.circle",
                            loading: busy,
                            action: submit
                        )
                    }
                    .padding(.top, Theme.spacing.xs)
                }
                .padding(.horizontal, Theme.spacing.lg)
                .padding(.top, Theme.spacing.lg)
                .padding(.bottom, Theme.spacing.lg)
                .background(Theme.colors.surface)
                .clipShape(RoundedRectangle(cornerRadius: Theme.radii.lg, style: .continuous))
                .overlay(alignment: .top) {
                    RoundedRectangle(cornerRadius: Theme.radii.lg, style: .continuous)
                        .stroke(Theme.colors.border, lineWidth: 0.5)
                }
                .ignoresSafeArea(edges: .bottom)
            }
        }
        .scrollDismissesKeyboard(.interactively)
        .background(Theme.colors.background)
        .animation(Motion.entrance(), value: creating)
        .onAppear {
            withAnimation(Motion.entrance(0.42)) {
                appeared = true
            }
        }
    }
}
