package media

import (
	"testing"
)

func TestClassify(t *testing.T) {
	cases := []struct {
		rel, kind string
		want      Guess
	}{
		{"The.Matrix.1999.1080p.BluRay.x264-GRP.mkv", "auto", Guess{Kind: Movie, Title: "The Matrix", Year: 1999, Quality: "1080p"}},
		{"Blade Runner 2049 (2017)/Blade Runner 2049 (2017).mkv", "auto", Guess{Kind: Movie, Title: "Blade Runner 2049", Year: 2017}},
		{"2012 (2009).mp4", "auto", Guess{Kind: Movie, Title: "2012", Year: 2009}},
		{"Kon-Tiki.2012.NORWEGIAN.720p.WEB-DL/grp-kontiki.mkv", "auto", Guess{Kind: Movie, Title: "Kon-Tiki", Year: 2012, Quality: "720p"}},
		{"Aliens.1986.Extended.Cut.2160p.UHD.mkv", "auto", Guess{Kind: Movie, Title: "Aliens", Year: 1986, Quality: "2160p", Edition: "Extended Cut"}},
		{"Breaking.Bad.S01E02.720p.HDTV.mkv", "auto", Guess{Kind: Episode, Show: "Breaking Bad", Season: 1, Episode: 2, Quality: "720p"}},
		{"Skam/Season 2/Skam - S02E05 - Hvem er du.mkv", "auto", Guess{Kind: Episode, Show: "Skam", Season: 2, Episode: 5, Title: "Hvem er du"}},
		{"Lilyhammer/Sesong 3/03 - Ny start.mp4", "auto", Guess{Kind: Episode, Show: "Lilyhammer", Season: 3, Episode: 3, Title: "Ny start"}},
		{"Friends/S10/friends.10x17.the.last.one.avi", "auto", Guess{Kind: Episode, Show: "friends", Season: 10, Episode: 17, Title: "the last one"}},
		{"Doctor.Who.2005.S04E12E13.mkv", "auto", Guess{Kind: Episode, Show: "Doctor Who", Year: 2005, Season: 4, Episode: 12, EpisodeEnd: 13}},
		{"Exit.S01.1080p.WEB/Exit.S01E03.mkv", "auto", Guess{Kind: Episode, Show: "Exit", Season: 1, Episode: 3}},
		{"Dark/Season 1/Episode 4.mkv", "auto", Guess{Kind: Episode, Show: "Dark", Season: 1, Episode: 4}},
		{"Seinfeld/Specials/01 The Pitch.mkv", "auto", Guess{Kind: Episode, Show: "Seinfeld", Season: 0, Episode: 1, Title: "The Pitch"}},
		{"Telefon/VID_20230617_141502.mp4", "auto", Guess{Kind: HomeVideo, Title: "Telefon"}},
		{"Sommer på Hvaler 2019/IMG_4512.MOV", "auto", Guess{Kind: HomeVideo, Title: "Sommer på Hvaler 2019", Year: 2019}},
		{"Lilyhammer/Sesong 1/Lilyhammer.S01E01.720p.mkv", "auto", Guess{Kind: Episode, Show: "Lilyhammer", Season: 1, Episode: 1, Quality: "720p"}},
		{"2021-12-24 18.03.11.mp4", "auto", Guess{Kind: HomeVideo, Title: "2021-12-24 18.03.11"}},
		{"Familie/Bursdag Emma.mp4", "auto", Guess{Kind: HomeVideo, Title: "Bursdag Emma"}},
		{"a-ha - Take On Me (Official Video).mp4", "auto", Guess{Kind: MusicVideo, Artist: "a-ha", Title: "Take On Me"}},
		{"Musikkvideoer/Kygo - Firestone.mkv", "auto", Guess{Kind: MusicVideo, Artist: "Kygo", Title: "Firestone"}},
		{"Inception (2010)/Featurettes/Dream Levels.mkv", "auto", Guess{Kind: Extra, Title: "Dream Levels"}},
		{"Inception.2010.sample.mkv", "auto", Guess{Kind: Extra}},
		{"Some Random Clip.mp4", "movies", Guess{Kind: Movie, Title: "Some Random Clip"}},
		{"Opptak/klipp1.mp4", "home", Guess{Kind: HomeVideo, Title: "klipp1"}},
	}
	for _, c := range cases {
		g := Classify(c.rel, c.kind)
		w := c.want
		if g.Kind != w.Kind || (w.Title != "" && g.Title != w.Title) || (w.Kind == Episode && w.Title == "" && g.Title != "") || g.Year != w.Year || g.Show != w.Show || g.Season != w.Season ||
			g.Episode != w.Episode || g.EpisodeEnd != w.EpisodeEnd || g.Artist != w.Artist || (w.Quality != "" && g.Quality != w.Quality) ||
			(w.Edition != "" && g.Edition != w.Edition) {
			t.Errorf("%s:\n got %+v\nwant %+v", c.rel, g, w)
		}
	}
	if g := Classify("Telefon/VID_20230617_141502.mp4", "auto"); g.Date.Year() != 2023 || g.Date.Month() != 6 || g.Date.Hour() != 14 {
		t.Errorf("date: %v", g.Date)
	}
}
