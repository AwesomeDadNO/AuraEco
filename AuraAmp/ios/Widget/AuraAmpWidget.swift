import WidgetKit
import SwiftUI

// Add this file to an iOS Widget Extension target in Xcode.
// The iOS host app must write playback metadata to the same App Group.
struct AuraAmpEntry: TimelineEntry {
    let date: Date
    let title: String
    let artist: String
    let playing: Bool
}
struct AuraAmpProvider: TimelineProvider {
    func placeholder(in context: Context) -> AuraAmpEntry {
        AuraAmpEntry(date: .now, title: "AURA AMP", artist: "Music Experience", playing: false)
    }
    func getSnapshot(in context: Context, completion: @escaping (AuraAmpEntry) -> Void) {
        completion(read())
    }
    func getTimeline(in context: Context, completion: @escaping (Timeline<AuraAmpEntry>) -> Void) {
        let entry = read()
        completion(Timeline(entries: [entry], policy: .after(entry.date.addingTimeInterval(600))))
    }
    private func read() -> AuraAmpEntry {
        let snapshot = AuraAmpCompanionSnapshot.read()
        return AuraAmpEntry(
            date: .now,
            title: snapshot?.title ?? "AURA AMP",
            artist: snapshot?.artist ?? "Open to play music",
            playing: snapshot?.playing ?? false
        )
    }
}
struct AuraAmpWidgetView: View {
    let entry: AuraAmpEntry
    var body: some View {
        Link(destination: AuraAmpCompanionSnapshot.playerURL) {
            HStack(spacing: 12) {
                Image(systemName: "waveform")
                    .font(.title2).foregroundStyle(.white)
                    .frame(width: 52, height: 52)
                    .background(.orange, in: RoundedRectangle(cornerRadius: 14))
                VStack(alignment: .leading, spacing: 5) {
                    Text(entry.title).font(.headline).lineLimit(1)
                    Text(entry.artist).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                }
                Spacer(minLength: 0)
                if entry.playing {
                    Image(systemName: "speaker.wave.2.fill")
                        .foregroundStyle(.orange)
                        .accessibilityLabel("Playing")
                }
            }
            .padding(14)
        }
        .widgetURL(AuraAmpCompanionSnapshot.playerURL)
    }
}
struct AuraAmpWidget: Widget {
    let kind = "AuraAmpWidget"
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: kind, provider: AuraAmpProvider()) { entry in
            AuraAmpWidgetView(entry: entry)
                .containerBackground(for: .widget) { Color(.systemBackground) }
        }
        .configurationDisplayName("AURA AMP")
        .description("Your music at a glance")
        .supportedFamilies([.systemMedium])
    }
}
