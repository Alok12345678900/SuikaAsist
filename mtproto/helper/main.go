package main

import (
	"context"
	"fmt"
	"os"
	"strconv"

	"github.com/gotd/td/session"
	"github.com/gotd/td/telegram"
	"github.com/gotd/td/telegram/downloader"
	"github.com/gotd/td/telegram/message"
	"github.com/gotd/td/telegram/message/styling"
	"github.com/gotd/td/telegram/uploader"
	"github.com/gotd/td/tg"
)

// down <session> <msgID> <dest> | up <session> <chatID> <file> <name> <mime> <caption>
func main() {
	if err := run(os.Args[1:]); err != nil {
		fmt.Println(err)
		os.Exit(1)
	}
}

func run(a []string) error {
	id, err := strconv.Atoi(os.Getenv("TG_API_ID"))
	if err != nil {
		return err
	}
	c := telegram.NewClient(id, os.Getenv("TG_API_HASH"), telegram.Options{
		SessionStorage: &session.FileStorage{Path: a[1]}, NoUpdates: true,
	})
	ctx := context.Background()
	return c.Run(ctx, func(ctx context.Context) error {
		st, err := c.Auth().Status(ctx)
		if err != nil {
			return err
		}
		if !st.Authorized {
			if _, err := c.Auth().Bot(ctx, os.Getenv("TG_BOT_TOKEN")); err != nil {
				return err
			}
		}
		api := c.API()
		if a[0] == "down" {
			n, err := strconv.Atoi(a[2])
			if err != nil {
				return err
			}
			r, err := api.MessagesGetMessages(ctx, []tg.InputMessageClass{&tg.InputMessageID{ID: n}})
			if err != nil {
				return err
			}
			list, ok := r.AsModified()
			if !ok || len(list.GetMessages()) == 0 {
				return fmt.Errorf("message not found")
			}
			m, ok := list.GetMessages()[0].(*tg.Message)
			if !ok {
				return fmt.Errorf("message not found")
			}
			media, ok := m.Media.(*tg.MessageMediaDocument)
			if !ok {
				return fmt.Errorf("not a document")
			}
			doc, ok := media.Document.(*tg.Document)
			if !ok {
				return fmt.Errorf("document gone")
			}
			_, err = downloader.NewDownloader().Download(api, doc.AsInputDocumentFileLocation()).ToPath(ctx, a[3])
			return err
		}
		chat, err := strconv.ParseInt(a[2], 10, 64)
		if err != nil {
			return err
		}
		up := uploader.NewUploader(api).WithPartSize(uploader.MaximumPartSize)
		f, err := up.FromPath(ctx, a[3])
		if err != nil {
			return err
		}
		// Bots may use access hash 0 for users who have written to them.
		_, err = message.NewSender(api).WithUploader(up).To(&tg.InputPeerUser{UserID: chat}).
			Media(ctx, message.UploadedDocument(f, styling.Plain(a[6])).Filename(a[4]).MIME(a[5]).ForceFile(true))
		return err
	})
}
