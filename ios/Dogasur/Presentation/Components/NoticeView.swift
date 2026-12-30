import SwiftUI
import UIKit

enum NoticeTone {
    case info, warning, problem

    var icon: String {
        switch self {
        case .info: return "info.circle"
        case .warning: return "exclamationmark.triangle"
        case .problem: return "exclamationmark.circle"
        }
    }

    var color: Color {
        switch self {
        case .info: return Theme.colors.textSecondary
        case .warning: return Theme.colors.warning
        case .problem: return Theme.colors.danger
        }
    }

    var background: Color {
        switch self {
        case .info: return Theme.colors.surfaceHigh
        case .warning: return Theme.colors.warningSoft
        case .problem: return Theme.colors.dangerSoft
        }
    }

    var border: Color {
        switch self {
        case .info: return Theme.colors.border
        default: return .clear
        }
    }
}

/// Inline status message. Problems get one error haptic + one announcement per new text.
struct NoticeView: View {
    let tone: NoticeTone
    let text: String
    var title: String?

    var body: some View {
        HStack(alignment: .top, spacing: Theme.spacing.ms) {
            Image(systemName: tone.icon)
                .font(.system(size: 18, weight: .semibold))
                .foregroundStyle(tone.color)
                .padding(.top, 1)
            VStack(alignment: .leading, spacing: 2) {
                if let title {
                    Text(title)
                        .font(.system(size: Theme.typography.label, weight: .bold))
                        .foregroundStyle(tone == .info ? Theme.colors.textPrimary : tone.color)
                }
                Text(text)
                    .font(.system(size: Theme.typography.label))
                    .foregroundStyle(tone == .problem && title == nil ? tone.color : Theme.colors.textPrimary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            Spacer(minLength: 0)
        }
        .padding(.horizontal, Theme.spacing.md)
        .padding(.vertical, Theme.spacing.ms)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(tone.background)
        .clipShape(RoundedRectangle(cornerRadius: Theme.radii.md, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: Theme.radii.md, style: .continuous).stroke(tone.border, lineWidth: 0.5))
        .transition(.opacity)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(tone == .problem ? .isStaticText : [])
        .onAppear {
            if tone == .problem {
                Haptics.error()
                UIAccessibility.post(notification: .announcement, argument: text)
            }
        }
    }
}
